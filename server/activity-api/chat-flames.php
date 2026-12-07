<?php
declare(strict_types=1);

function flameDays(array $state, int $today, int $month): array {
    $expired = $state['days'] > 0 && $state['last_day'] < $today - 1;
    if ($expired) {
        $state['lost_day'] = $state['last_day'];
        $state['lost_days'] = $state['days'];
    }
    $burnedDay = $state['lost_day'] > 0 && $state['lost_day'] < $today - 2 ? $state['lost_day'] : 0;
    return [
        'last_day' => $state['last_day'],
        'days' => $expired ? 0 : $state['days'],
        'lost_day' => $burnedDay === 0 ? $state['lost_day'] : 0,
        'lost_days' => $burnedDay === 0 ? $state['lost_days'] : 0,
        'burned_day' => $burnedDay,
        'remaining' => $state['restore_month'] === $month ? 3 - $state['restores'] : 3,
        'revision' => $state['revision'],
        'day' => $today,
    ];
}

function flameApply(array $state, array $ranges): array {
    foreach ($ranges as [$first, $last]) {
        $previous = $state['last_day'];
        if ($last <= $previous) continue;
        if ($first <= $previous + 1) {
            $state['days'] += $last - $previous + (int) ($state['days'] === 0);
        } else {
            if ($state['days'] > 0) {
                $state['lost_day'] = $previous;
                $state['lost_days'] = $state['days'];
            }
            $state['days'] = $last > $first ? $last - $first + 1 : 0;
        }
        $state['last_day'] = $last;
    }
    return $state;
}

function flameBackfill(array $state, array $ranges): array {
    $result = flameApply($state, $ranges);
    $history = flameApply(array_fill_keys(array_keys($state), 0), $ranges);
    if ($history['last_day'] === $result['last_day']) {
        $result['days'] = max($result['days'], $history['days']);
        $latest = $ranges[array_key_last($ranges)] ?? null;
        if ($latest !== null && $result['lost_day'] >= $latest[0] && $result['lost_day'] <= $latest[1]) {
            $result['lost_day'] = $result['lost_days'] = 0;
        }
    }
    return $result;
}

function flameRestore(array $state, int $today, int $month, int $lostDay): array {
    $status = flameDays($state, $today, $month);
    if ($lostDay <= 0 || $status['lost_day'] !== $lostDay || $status['remaining'] <= 0) return $state;

    $state['days'] = $status['lost_days'] + ($state['last_day'] >= $today - 1 ? $state['days'] : 0);
    $state['last_day'] = $today;
    $state['lost_day'] = $state['lost_days'] = 0;
    $state['restore_month'] = $month;
    $state['restores'] = 4 - $status['remaining'];
    return $state;
}

function flameArchivedBurn(array $previous, array $next, int $today, int $month): int {
    $burned = flameDays($previous, $today, $month)['burned_day'];
    if ($burned === 0 || $next['lost_day'] < $burned) return 0;
    $status = flameDays($next, $today, $month);
    return max($status['lost_day'], $status['burned_day']) > $burned ? $burned : 0;
}

function flameRanges(mixed $value, int $today): array {
    if (!is_array($value) || !array_is_list($value) || count($value) > 2) throw new InvalidArgumentException();
    $previous = 0;
    foreach ($value as $range) {
        if (!is_array($range) || !array_is_list($range) || count($range) !== 2) throw new InvalidArgumentException();
        [$first, $last] = $range;
        if (!is_int($first) || !is_int($last) || $first <= $previous || $first > $last || $last > $today) {
            throw new InvalidArgumentException();
        }
        $previous = $last;
    }
    return $value;
}

function flameCalendar(): array {
    $now = new DateTimeImmutable('now', new DateTimeZone('Europe/Moscow'));
    $midnight = $now->setTime(0, 0);
    return [
        intdiv($midnight->getTimestamp() + $midnight->getOffset(), 86400),
        (int) $now->format('Ym'),
        $midnight->modify('+1 day')->getTimestamp() - $now->getTimestamp(),
    ];
}

function chatFlameList(PDO $pdo, int $userId): array {
    [$today, , $secondsToMidnight] = flameCalendar();
    $query = $pdo->prepare('SELECT user_low, user_high, days, last_day, lost_day, lost_days FROM chat_flames
        WHERE user_low>0 AND (user_low=? OR user_high=?)
        AND ((days>0 AND last_day>=?) OR (days=0 AND lost_days>0 AND lost_day=?))');
    $query->execute([$userId, $userId, $today - 2, $today - 2]);
    $flames = [];
    while ($row = $query->fetch(PDO::FETCH_ASSOC)) {
        $peerId = (int) $row['user_low'] === $userId ? $row['user_high'] : $row['user_low'];
        $flames[$peerId] = (int) $row['days'] > 0
            ? [(int) $row['days'], (int) $row['last_day']]
            : [(int) $row['lost_days'], (int) $row['lost_day']];
    }
    return ['ok' => true, 'day' => $today, 'seconds_to_midnight' => $secondsToMidnight, 'flames' => (object) $flames];
}

function flamePetName(mixed $value): string {
    if (!is_string($value)) throw new InvalidArgumentException();
    $name = trim($value);
    if (preg_match('/\A[^\p{Cc}\p{Zl}\p{Zp}]{0,32}\z/u', $name) !== 1) throw new InvalidArgumentException();
    return $name;
}

function flameRenameKey(string $prefix, int $id): string {
    return $prefix . sprintf('%010d', $id);
}

function flamePetEvents(PDO $pdo, string $prefix, ?int $after = null, bool $namesOnly = false): array {
    $sql = 'SELECT setting_value FROM app_settings WHERE setting_key LIKE ?';
    $args = [$prefix . '%'];
    if ($namesOnly) $sql .= " AND JSON_EXTRACT(setting_value, '$.kind') IS NULL";
    if ($after !== null) {
        $sql .= ' AND setting_key > ? ORDER BY setting_key LIMIT 50';
        $args[] = flameRenameKey($prefix, $after);
    } else {
        $sql .= ' ORDER BY setting_key DESC LIMIT 1';
    }
    $query = $pdo->prepare($sql);
    $query->execute($args);
    return array_map(static fn(string $event) => json_decode($event, true, flags: JSON_THROW_ON_ERROR),
        $query->fetchAll(PDO::FETCH_COLUMN));
}

function flameGroupAdmin(int $userId, int $peerId, bool $supergroup): bool {
    $token = (string) (appConfig()['bot_token'] ?? '');
    if ($token === '') return false;
    $chatId = $peerId - ($supergroup ? 1_000_000_000_000 : 0);
    $context = stream_context_create(['http' => ['timeout' => 5]]);
    $response = json_decode((string) @file_get_contents(
        'https://api.telegram.org/bot' . $token . '/getChatAdministrators?chat_id=' . $chatId,
        false, $context), true);
    if (($response['ok'] ?? false) !== true) return false;
    foreach ($response['result'] as $admin) {
        if (($admin['user']['id'] ?? null) === $userId
                && in_array($admin['status'] ?? null, ['creator', 'administrator'], true)) return true;
    }
    return false;
}

function flamePetChanges(array $request): array {
    if (!array_key_exists('outfit', $request)) {
        $slot = $request['slot'] ?? null;
        $value = $request['style'] ?? null;
        if (!in_array($slot, ['hat', 'scarf'], true) || !is_int($value) || $value < 0 || $value > 2) {
            throw new InvalidArgumentException();
        }
        return [$slot => $value];
    }
    $outfit = $request['outfit'];
    if (!is_array($outfit) || $outfit === []) throw new InvalidArgumentException();
    // Older clients can send this field in the same request as an outfit change.
    if (array_key_exists('auto_fit', $outfit)) {
        if (!in_array($outfit['auto_fit'], [0, 1], true)) throw new InvalidArgumentException();
        unset($outfit['auto_fit']);
    }
    $ids = [
        'headwear' => [2, 3, 4, 51, 52, 53, 78, 79, 80, 54, 55, 56, 57, 58, 5, 6, 7, 8, 9],
        'handheld' => [33, 34, 35, 67, 68, 69, 94, 95, 96, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45],
        'facewear' => [27, 28, 29, 62, 63, 64, 92, 93, 70, 71, 72, 73, 74, 15, 16, 17, 18, 19],
        'buckets' => [107, 108, 109, 97, 98, 99, 100],
        'tops' => [110, 111, 112, 117, 118, 120, 121],
        'bottoms' => [113, 114, 115, 116, 122, 123],
        'form' => [119],
    ];
    foreach ($outfit as $slot => $value) {
        $id = is_array($value) ? ($value['id'] ?? null) : $value;
        if (!isset($ids[$slot]) || !is_int($id) || ($id !== 0 && !in_array($id, $ids[$slot], true))) {
            throw new InvalidArgumentException();
        }
        if ($slot === 'form' && is_array($value)) throw new InvalidArgumentException();
        if (is_array($value)) {
            foreach (['x' => [-100, 100], 'y' => [-100, 100], 'scale' => [50, 150]] as $key => [$min, $max]) {
                $number = $value[$key] ?? null;
                if (!is_int($number) || $number < $min || $number > $max) throw new InvalidArgumentException();
            }
        }
    }
    // Keep the form separate so clothing and placements still fit in setting_value.
    $changes = [];
    if (array_key_exists('form', $outfit)) {
        $changes['form'] = $outfit['form'];
        unset($outfit['form']);
    }
    if ($outfit !== []) $changes['outfit'] = $outfit;
    return $changes;
}

function flameMergeOutfit(array $previous, array $changes): array {
    $outfit = $previous;
    foreach ($changes as $slot => $value) {
        $id = is_array($value) ? $value['id'] : $value;
        if (is_int($value) && $id === ($previous[$slot] ?? 0)) continue;
        $outfit[$slot] = $id;
        if ($id === 0 || is_int($value) || ($value['x'] === 0 && $value['y'] === 0 && $value['scale'] === 100)) {
            unset($outfit['placements'][$slot]);
        } else {
            $outfit['placements'][$slot] = [$value['x'], $value['y'], $value['scale']];
        }
    }
    if (empty($outfit['placements'])) unset($outfit['placements']);
    return $outfit;
}

function flameHumanoidClothingChanged(int $oldForm, int $form, array $oldOutfit, array $outfit): bool {
    if ($form !== 119) return false;
    $humanoidSlots = static fn(array $items): array => array_diff(
        array_intersect_key($items, ['tops' => true, 'bottoms' => true]),
        [0, 120, 121, 122, 123]
    );
    $clothing = $humanoidSlots($outfit);
    return $clothing !== [] && ($oldForm !== $form || $humanoidSlots($oldOutfit) != $clothing);
}

function chatFlameRequest(PDO $pdo, int $userId, int $peerId, string $action, array $request): array {
    [$today, $month, $secondsToMidnight] = flameCalendar();
    $groupId = abs($peerId) + (($request['supergroup'] ?? false) === true ? 1_000_000_000_000 : 0);
    $pair = $peerId < 0 ? [0, $groupId] : [min($userId, $peerId), max($userId, $peerId)];
    $eventKey = 'flame_restore_event:' . implode(':', $pair);
    $historyKey = 'flame_history_v2:' . implode(':', $pair);
    $restorePrefix = 'flame-restore:' . implode(':', $pair) . ':';
    $renamePrefix = 'flame-rename:' . implode(':', $pair) . ':';
    $rename = $action === 'flame_rename';
    $toggle = $action === 'flame_pet_toggle';
    $style = $action === 'flame_pet_style';
    $petWrite = $rename || $toggle || $style;
    $enabled = $request['enabled'] ?? null;
    if ($toggle && ($peerId >= 0 || !is_bool($enabled))) throw new InvalidArgumentException();
    $changes = $style ? flamePetChanges($request) : [];
    $petName = $rename ? flamePetName($request['pet_name'] ?? null) : null;
    $renameAfter = $request['rename_after'] ?? null;
    $restoreAfter = $request['restore_after'] ?? null;
    foreach ([$renameAfter, $restoreAfter] as $after) {
        if ($after !== null && (!is_int($after) || $after < 0 || $after > 9999999999)) throw new InvalidArgumentException();
    }
    $empty = array_fill_keys(['last_day', 'days', 'lost_day', 'lost_days', 'restore_month', 'restores', 'revision'], 0);
    $write = $action !== 'flame_get' && ($request['day'] ?? null) === $today;
    $ranges = $action === 'flame_sync' && $write ? flameRanges($request['ranges'] ?? null, $today) : [];
    $backfill = ($request['backfill'] ?? false) === true;
    $write = $write && ($action === 'flame_restore' || $ranges !== []);
    if ($write) {
        $pdo->beginTransaction();
        $pdo->prepare('INSERT IGNORE INTO chat_flames (user_low,user_high) VALUES (?,?)')->execute($pair);
    }
    if ($petWrite) $pdo->beginTransaction();
    $select = $pdo->prepare('SELECT last_day,days,lost_day,lost_days,restore_month,restores,revision FROM chat_flames WHERE user_low=? AND user_high=?' . ($write || $petWrite ? ' FOR UPDATE' : ''));
    $select->execute($pair);
    $row = $select->fetch(PDO::FETCH_ASSOC);
    $state = $row ? array_map('intval', $row) : $empty;
    $petPrefix = 'flame-pet:' . implode(':', $pair) . ':';
    $settings = $pdo->prepare('SELECT setting_key, setting_value FROM app_settings WHERE setting_key IN (?, ?, ?, ?, ?)');
    $settings->execute([$petPrefix . 'enabled', $petPrefix . 'hat', $petPrefix . 'scarf',
        $petPrefix . 'outfit', $petPrefix . 'form']);
    $values = $settings->fetchAll(PDO::FETCH_KEY_PAIR);
    $petEnabled = $peerId > 0 || ($values[$petPrefix . 'enabled'] ?? '') === '1';
    $previousForm = (int) ($values[$petPrefix . 'form'] ?? 0);
    $previousOutfit = json_decode($values[$petPrefix . 'outfit'] ?? '{}', true, flags: JSON_THROW_ON_ERROR);
    $outfit = $previousOutfit;
    $outfitChanged = false;
    if ($petWrite) {
        $status = flameDays($state, $today, $month);
        if (!$row || ($toggle ? ($enabled && $status['days'] <= 0)
                : (!$petEnabled || ($status['days'] <= 0 && $status['lost_days'] <= 0)))) {
            $pdo->rollBack();
            return ['ok' => false, 'pet_unavailable' => true];
        }
        if ($toggle) {
            $changes['enabled'] = (int) $enabled;
            $petEnabled = $enabled;
        }
        foreach ($changes as $slot => $value) {
            $key = $petPrefix . $slot;
            if ($slot === 'outfit') {
                $outfit = flameMergeOutfit($previousOutfit, $value);
                if ($outfit === $previousOutfit) continue;
                $value = json_encode($outfit, JSON_THROW_ON_ERROR);
            } elseif ($style && (int) ($values[$key] ?? 0) === $value) {
                continue;
            }
            $outfitChanged = $style;
            $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?)
                ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value)')->execute([$key, (string) $value]);
            $values[$key] = $value;
        }
    }
    $petOutfit = (object) $outfit;
    if (isset($values[$petPrefix . 'form'])) $petOutfit->form = (int) $values[$petPrefix . 'form'];
    $pet = [
        'pet_enabled' => $petEnabled,
        'pet_hat' => (int) ($values[$petPrefix . 'hat'] ?? 0),
        'pet_scarf' => (int) ($values[$petPrefix . 'scarf'] ?? 0),
        'pet_outfit' => $petOutfit,
    ];
    if ($petWrite || $action === 'flame_get') {
        $latestName = flamePetEvents($pdo, $renamePrefix, null, true)[0]['name'] ?? '';
        $nameChanged = $rename && $petName !== $latestName;
        if ($nameChanged || $outfitChanged) {
            $last = flamePetEvents($pdo, $renamePrefix)[0] ?? null;
            $event = ['id' => ($last['id'] ?? 0) + 1, 'date' => time(), 'user_id' => $userId];
            $event += $nameChanged ? ['name' => $petName] : ['kind' => 'outfit'];
            if ($outfitChanged && flameHumanoidClothingChanged($previousForm, $petOutfit->form ?? 0, $previousOutfit, $outfit)) {
                $event['clothing_fitted'] = true;
            }
            $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?)')
                ->execute([flameRenameKey($renamePrefix, $event['id']),
                    json_encode($event, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR)]);
        }
        $pet['pet_name'] = $nameChanged ? $petName : $latestName;
        if ($renameAfter !== null) {
            $namesOnly = ($request['pet_events'] ?? false) !== true;
            $pet['rename_events'] = flamePetEvents($pdo, $renamePrefix, $renameAfter, $namesOnly);
        }
    }
    if ($petWrite) $pdo->commit();
    $restored = false;
    if ($write) {
        $next = $state;
        if ($action === 'flame_restore' && is_int($request['lost_day'] ?? null)) {
            $next = flameRestore($state, $today, $month, $request['lost_day']);
            $restored = $next !== $state;
        } elseif ($action === 'flame_sync' && ($request['revision'] ?? null) === $state['revision']) {
            $next = $backfill ? flameBackfill($state, $ranges) : flameApply($state, $ranges);
            if ($backfill && ($request['history_complete'] ?? false) === true) {
                $pdo->prepare("INSERT IGNORE INTO app_settings (setting_key,setting_value) VALUES (?, '1')")
                    ->execute([$historyKey]);
            }
        }
        if ($next !== $state) {
            $archivedBurn = flameArchivedBurn($state, $next, $today, $month);
            $state = $next;
            $state['revision']++;
            $pdo->prepare('UPDATE chat_flames SET last_day=?,days=?,lost_day=?,lost_days=?,restore_month=?,restores=?,revision=? WHERE user_low=? AND user_high=?')
                ->execute([...array_values($state), ...$pair]);
            if ($restored) {
                $event = json_encode(['id' => $state['revision'], 'date' => time(), 'user_id' => $userId, 'lost_day' => $request['lost_day'],
                    'day' => $today, 'remaining' => 3 - $state['restores']]);
                $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?)')
                    ->execute([flameRenameKey($restorePrefix, $state['revision']), $event]);
                $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?) ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value)')
                    ->execute([$eventKey, $event]);
            } elseif ($archivedBurn > 0) {
                $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?)')
                    ->execute([flameRenameKey($restorePrefix, $state['revision']),
                        json_encode(['id' => $state['revision'], 'burned_day' => $archivedBurn], JSON_THROW_ON_ERROR)]);
            }
        }
        $pdo->commit();
    }
    $title = $request['group_title'] ?? null;
    if ($peerId < 0 && ($row || $write) && is_string($title) && mb_check_encoding($title, 'UTF-8')) {
        $title = mb_substr(trim($title), 0, 128);
        if ($title !== '') {
            $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?)
                ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value)')
                ->execute(['flame_group_title:' . $groupId, $title]);
        }
    }
    $event = $pdo->prepare('SELECT setting_value FROM app_settings WHERE setting_key=?');
    $event->execute([$eventKey]);
    if ($restoreAfter !== null) $pet['restore_events'] = flamePetEvents($pdo, $restorePrefix, $restoreAfter);
    $history = $pdo->prepare('SELECT setting_value FROM app_settings WHERE setting_key=?');
    $history->execute([$historyKey]);
    return flameDays($state, $today, $month) + $pet + [
        'history_complete' => $history->fetchColumn() !== false,
        'restore_event' => json_decode((string) $event->fetchColumn(), true),
        'ok' => true,
        'restored' => $restored,
        'seconds_to_midnight' => $secondsToMidnight,
    ];
}
