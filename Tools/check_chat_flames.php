<?php
declare(strict_types=1);

require __DIR__ . '/../server/activity-api/chat-flames.php';
require __DIR__ . '/../server/activity-api/admin-flames.php';

function check(bool $condition, string $label): void {
    if (!$condition) throw new RuntimeException($label);
}

[$today] = flameCalendar();
check(adminFlameDay(adminFlameDate($today), $today) === $today, 'Admin date uses the streak calendar');
foreach (['2026-02-30', adminFlameDate($today + 1), ['2026-11-17']] as $invalidDate) {
    try {
        adminFlameDay($invalidDate, $today);
        throw new RuntimeException('Invalid admin date accepted');
    } catch (InvalidArgumentException) {
    }
}

$empty = array_fill_keys(['last_day', 'days', 'lost_day', 'lost_days', 'restore_month', 'restores', 'revision'], 0);
$month = 202611;
$firstDay = flameApply($empty, [[99, 99]]);
check($firstDay['days'] === 0 && $firstDay['last_day'] === 99, 'Remember the first mutual day without showing a flame');
check(flameDays($firstDay, 101, $month)['lost_day'] === 0, 'An isolated day is not restorable');
check(flameApply($firstDay, [[100, 100]])['days'] === 2, 'The flame starts at two qualifying days');
check(flameApply($firstDay, [[101, 101]])['days'] === 0, 'Nonconsecutive days do not light the flame');
$first = flameApply($empty, [[99, 102]]);
check($first['days'] === 4 && $first['last_day'] === 102, 'Backfill every qualifying day in an existing streak');
check(flameApply($firstDay, [[99, 102]]) === $first, 'History backfill matches incremental sync');
$short = array_replace($first, ['days' => 2, 'lost_day' => 100, 'lost_days' => 5]);
check(flameBackfill($short, [[99, 102]]) === $first, 'History repairs an active cached streak without requiring another message');
$long = flameBackfill($empty, [[99, 498]]);
check($long['days'] === 400, 'History counts hundreds of consecutive qualifying days');
check(flameBackfill($restoredState = array_replace($first, ['days' => 105]), [[99, 102]]) === $restoredState,
    'Rescanning preserves a larger existing streak');

check(flameDays($first, 103, $month)['lost_days'] === 0, 'One day to complete the exchange');
check(flameDays($first, 104, $month)['lost_days'] === 4, 'Expire and offer recovery at the next midnight');
check(flameDays($first, 104, $month)['burned_day'] === 0, 'No permanent loss during the recovery day');
check(flameDays($first, 105, $month)['lost_days'] === 0, 'Recovery ends the following midnight');
check(flameDays($first, 105, $month)['burned_day'] === 102, 'Publish the original streak day after permanent loss');
check(flameRestore($first, 105, $month, 102) === $first, 'Expired streak cannot be restored');
check(flameApply($first, [[101, 102]]) === $first, 'Repeated sync is idempotent');
check(flameApply($first, [[103, 103]])['days'] === 5, 'A contiguous day extends the streak');

$restarted = flameApply($first, [[104, 104]]);
check($restarted['days'] === 0 && $restarted['lost_days'] === 4, 'New pending streak can coexist with recovery');
check(flameDays($restarted, 106, $month)['burned_day'] === 102, 'An expired pending day does not erase the permanent loss');
check(flameApply($restarted, [[106, 106]])['lost_day'] === 102, 'An abandoned pending series does not overwrite the last lost flame');
check(flameApply($restarted, [[105, 105]])['days'] === 2, 'A restarted series starts at two on the second day');
$restored = flameRestore($restarted, 104, $month, 102);
check($restored['days'] === 4 && $restored['last_day'] === 104, 'Recovery preserves the old count and today’s completed exchange');
check(flameRestore($restored, 104, $month, 102) === $restored, 'Recovery retries do not spend the quota');
$restoredBeforeExchange = flameRestore($first, 104, $month, 102);
check($restoredBeforeExchange['days'] === 4 && $restoredBeforeExchange['last_day'] === 104, 'Recovery activates today and preserves count before any exchange');
check(flameApply($restoredBeforeExchange, [[104, 104]]) === $restoredBeforeExchange, 'A later exchange does not count the restored day twice');
check(flameApply($restoredBeforeExchange, [[105, 105]])['days'] === 5, 'A restored series extends the next day');
$limit = $restoredBeforeExchange;
$limit['restores'] = 3;
check(flameDays($limit, 104, $month)['remaining'] === 0, 'Shared monthly cap');
check(flameRestore($limit, 106, $month, 104) === $limit, 'Fourth recovery denied');
check(flameRestore($limit, 106, 202612, 104)['restores'] === 1, 'Calendar month resets quota');
$longGap = flameApply($first, [[107, 109]]);
check(flameRestore($longGap, 110, $month, 102) === $longGap, 'Expired count cannot be added to a new streak');
check(flameDays($longGap, 110, $month)['days'] === 3, 'The new streak has its own count');
check(flameArchivedBurn($first, $longGap, 112, $month) === 102, 'Keep an earlier burn when a later loss replaces it');
check(flameArchivedBurn($first, flameApply($first, [[103, 109]]), 112, $month) === 0,
    'Late history proving a continuous streak does not archive a false burn');
check(flameRanges([[100, 102], [104, 104]], 104) === [[100, 102], [104, 104]], 'Accept chronological spans');
check(flamePetName('  Серийчик 🔥  ') === 'Серийчик 🔥', 'Trim and preserve the shared Unicode name');
check(flamePetName(' ') === '', 'An empty name resets the pet name');
foreach ([str_repeat('🔥', 33), "bad\nname", ['name']] as $invalidName) {
    try {
        flamePetName($invalidName);
        throw new RuntimeException('Invalid pet name accepted');
    } catch (InvalidArgumentException) {
    }
}
$placement = ['x' => -100, 'y' => 80, 'scale' => 150];
$previousOutfit = ['headwear' => 2, 'facewear' => 27];
$outfitChange = flamePetChanges(['outfit' => ['headwear' => ['id' => 2] + $placement]])['outfit'];
$merged = flameMergeOutfit($previousOutfit, $outfitChange);
check($merged['headwear'] === 2 && $merged['facewear'] === 27 && $merged['placements']['headwear'] === array_values($placement),
    'Placement-only changes preserve old-client item IDs and unrelated slots');
check(flameMergeOutfit($merged, $outfitChange) === $merged, 'Outfit retries are idempotent');
check(flameMergeOutfit($merged, ['headwear' => 2]) === $merged, 'An unchanged legacy slot preserves placement');
check(flameMergeOutfit($merged, ['headwear' => 3]) === ['headwear' => 3, 'facewear' => 27],
    'Legacy replacement resets placement');
check(flameMergeOutfit($merged, ['headwear' => ['id' => 0] + $placement]) === ['headwear' => 0, 'facewear' => 27],
    'Unequipped items lose placement');
$fullChanges = flamePetChanges(['outfit' => [
    'headwear' => ['id' => 58, 'x' => -100, 'y' => -100, 'scale' => 150],
    'handheld' => ['id' => 40, 'x' => -100, 'y' => -100, 'scale' => 150],
    'facewear' => ['id' => 74, 'x' => -100, 'y' => -100, 'scale' => 150],
    'buckets' => ['id' => 109, 'x' => -100, 'y' => -100, 'scale' => 150],
    'tops' => ['id' => 121, 'x' => -100, 'y' => -100, 'scale' => 150],
    'bottoms' => ['id' => 123, 'x' => -100, 'y' => -100, 'scale' => 150],
    'form' => 119,
    'auto_fit' => 1,
]]);
$fullOutfit = flameMergeOutfit([], $fullChanges['outfit']);
check(strlen(json_encode($fullOutfit)) <= 255, 'A complete outfit fits the existing database column');
$catalog = file(__DIR__ . '/../TMessagesProj/src/main/assets/bygram_flame/outfit/catalog.tsv', FILE_IGNORE_NEW_LINES);
foreach ($catalog as $line) {
    [$itemId, $slot] = explode("\t", $line);
    $itemId = (int) $itemId;
    $changes = flamePetChanges(['outfit' => [$slot => $itemId]]);
    check(($changes['outfit'][$slot] ?? $changes[$slot]) === $itemId, "Accept catalog item $slot/$itemId");
}
check($fullChanges['form'] === 119 && !isset($fullOutfit['form']), 'The humanoid form is stored separately from garment placements');
check(!isset($fullChanges['auto_fit']) && !isset($fullOutfit['auto_fit']), 'Legacy fit options do not affect outfit changes');
check(flamePetChanges(['outfit' => ['auto_fit' => 0]]) === [],
    'A legacy fit-only request does not write anything');
foreach ([2, ['id' => 1] + $placement] as $invalidFit) {
    try {
        flamePetChanges(['outfit' => ['auto_fit' => $invalidFit]]);
        throw new RuntimeException('Invalid automatic fit accepted');
    } catch (InvalidArgumentException) {
    }
}
check(flameMergeOutfit($fullOutfit, ['tops' => 0])['bottoms'] === 123,
    'Removing a top preserves the selected bottoms');
check(flamePetChanges(['outfit' => ['form' => 0]]) === ['form' => 0],
    'Switching to the classic form does not write the outfit');
check(flameHumanoidClothingChanged(0, 119, ['tops' => 110], ['tops' => 110]),
    'Humanoid form automatically fits existing clothes and sends a notice');
check(flameHumanoidClothingChanged(119, 119, ['tops' => 110], ['tops' => 110, 'bottoms' => 115]),
    'A new garment worn on the humanoid form sends a notice');
check(!flameHumanoidClothingChanged(0, 0, [], ['tops' => 110]), 'Classic clothing uses manual fit');
check(!flameHumanoidClothingChanged(119, 0, ['tops' => 110], ['tops' => 110]), 'Switching to classic does not announce automatic fit');
check(!flameHumanoidClothingChanged(119, 119, ['tops' => 110], ['tops' => 110, 'facewear' => 27]),
    'Accessory-only changes keep the ordinary outfit notice');
check(!flameHumanoidClothingChanged(119, 119, ['tops' => 110], ['tops' => 0]),
    'Removing the last garment does not announce automatic fit');
check(!flameHumanoidClothingChanged(0, 119, [], ['tops' => 120, 'bottoms' => 122]),
    'Round garments do not trigger the humanoid fitting notice');
check(!flameHumanoidClothingChanged(119, 119, ['tops' => 121, 'bottoms' => 115], ['tops' => 120, 'bottoms' => 115]),
    'Changing a hidden round garment preserves the visible humanoid outfit');
foreach ([120, ['id' => 119] + $placement] as $invalidForm) {
    try {
        flamePetChanges(['outfit' => ['form' => $invalidForm]]);
        throw new RuntimeException('Invalid form accepted');
    } catch (InvalidArgumentException) {
    }
}
foreach ([['id' => 2, 'x' => 101, 'y' => 0, 'scale' => 100],
          ['id' => 2, 'x' => 0, 'y' => 0, 'scale' => '100'], ['id' => 27] + $placement] as $invalidPlacement) {
    try {
        flamePetChanges(['outfit' => ['headwear' => $invalidPlacement]]);
        throw new RuntimeException('Invalid placement accepted');
    } catch (InvalidArgumentException) {
    }
}
try {
    flameRanges([[101, 105]], 104);
    throw new RuntimeException('Future spans rejected');
} catch (InvalidArgumentException) {
}

if (in_array('sqlite', PDO::getAvailableDrivers(), true)) {
    $pdo = new PDO('sqlite::memory:');
    $pdo->exec('CREATE TABLE chat_flames (user_low INTEGER, user_high INTEGER, days INTEGER, last_day INTEGER)');
    $insert = $pdo->prepare('INSERT INTO chat_flames VALUES (?, ?, ?, ?)');
    foreach ([[1, 2, 3, $today], [2, 7, 1, $today - 1], [2, 8, 0, $today],
              [2, 9, 5, $today - 2], [3, 4, 1, $today]] as $row) {
        $insert->execute($row);
    }
    $list = chatFlameList($pdo, 2);
    check((array) $list['flames'] === [1 => [3, $today], 7 => [1, $today - 1]], 'List contains only visible flames for either side of the pair');
    check(json_encode(chatFlameList($pdo, 6)['flames']) === '{}', 'Empty list preserves the peer map');
}

echo "PASS: flame streak, expiration, recovery, quota, and validation\n";
