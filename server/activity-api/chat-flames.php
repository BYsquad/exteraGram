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

function flamePetEvents(PDO $pdo, string $prefix, ?int $after = null): array {
    $sql = 'SELECT setting_value FROM app_settings WHERE setting_key LIKE ?';
    $args = [$prefix . '%'];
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

function chatFlameRequest(PDO $pdo, int $userId, int $peerId, string $action, array $request): array {
    [$today, $month, $secondsToMidnight] = flameCalendar();
    $groupId = abs($peerId) + (($request['supergroup'] ?? false) === true ? 1_000_000_000_000 : 0);
    $pair = $peerId < 0 ? [0, $groupId] : [min($userId, $peerId), max($userId, $peerId)];
    $eventKey = 'flame_restore_event:' . implode(':', $pair);
    $historyKey = 'flame_history_v2:' . implode(':', $pair);
    $restorePrefix = 'flame-restore:' . implode(':', $pair) . ':';
    $renamePrefix = 'flame-rename:' . implode(':', $pair) . ':';
    $rename = $action === 'flame_rename';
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
    if ($rename) $pdo->beginTransaction();
    $select = $pdo->prepare('SELECT last_day,days,lost_day,lost_days,restore_month,restores,revision FROM chat_flames WHERE user_low=? AND user_high=?' . ($write || $rename ? ' FOR UPDATE' : ''));
    $select->execute($pair);
    $row = $select->fetch(PDO::FETCH_ASSOC);
    $state = $row ? array_map('intval', $row) : $empty;
    $pet = [];
    if ($rename || $action === 'flame_get') {
        $latest = flamePetEvents($pdo, $renamePrefix)[0] ?? null;
        if ($rename) {
            $status = flameDays($state, $today, $month);
            if ($status['days'] <= 0 && $status['lost_days'] <= 0) {
                $pdo->rollBack();
                throw new InvalidArgumentException();
            }
            if ($petName !== ($latest['name'] ?? '')) {
                $latest = ['id' => ($latest['id'] ?? 0) + 1, 'date' => time(), 'user_id' => $userId, 'name' => $petName];
                $pdo->prepare('INSERT INTO app_settings (setting_key,setting_value) VALUES (?,?)')
                    ->execute([flameRenameKey($renamePrefix, $latest['id']),
                        json_encode($latest, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR)]);
            }
            $pdo->commit();
        }
        $pet['pet_name'] = $latest['name'] ?? '';
        if ($renameAfter !== null) $pet['rename_events'] = flamePetEvents($pdo, $renamePrefix, $renameAfter);
    }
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
