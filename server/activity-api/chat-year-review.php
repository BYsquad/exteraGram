<?php
declare(strict_types=1);

require __DIR__ . '/bootstrap.php';
require __DIR__ . '/account-sessions.php';

set_exception_handler(static function (Throwable $error): never {
    error_log('BYgram chat year review: ' . get_class($error) . ' ' . $error->getCode());
    jsonResponse(['ok' => false], 503);
});

if (($_SERVER['REQUEST_METHOD'] ?? '') !== 'POST') jsonResponse(['ok' => false], 405);
$raw = (string) file_get_contents('php://input', false, null, 0, 8193);
if (strlen($raw) > 8192) jsonResponse(['ok' => false], 413);
$request = json_decode($raw, true, 12);
$userId = $request['user_id'] ?? null;
$peers = $request['peers'] ?? null;
$revised = ($request['version'] ?? null) === 2;
if (!is_int($userId) || $userId <= 0 || !is_array($peers) || !array_is_list($peers)
    || count($peers) < 1 || count($peers) > 20) jsonResponse(['ok' => false], 400);

$header = (string) ($_SERVER['HTTP_AUTHORIZATION'] ?? '');
if (!str_starts_with($header, 'Bearer ') || !validAccountSession(substr($header, 7), $userId)) {
    jsonResponse(['ok' => false, 'needs_registration' => true], 401);
}

foreach ($peers as $row) {
    if (!is_array($row) || !array_is_list($row) || count($row) !== 2
        || !is_int($row[0]) || $row[0] <= 0 || $row[0] === $userId) jsonResponse(['ok' => false], 400);
    if ($row[1] === null) continue;
    if (!is_array($row[1]) || !array_is_list($row[1]) || count($row[1]) !== ($revised ? 15 : 14)
        || ($revised && $row[1][14] !== 2)) jsonResponse(['ok' => false], 400);
    foreach ($row[1] as $value) {
        if ((!is_int($value) && !is_float($value)) || !is_finite((float) $value) || $value < 0
            || $value > 2147483647) jsonResponse(['ok' => false], 400);
    }
    if ($row[1][0] + $row[1][7] + $row[1][5] + $row[1][12] <= 0) jsonResponse(['ok' => false], 400);
}

$pdo = db();
$rateKey = 'year_review:' . $userId;
$pdo->prepare('INSERT INTO api_rate_limits (rate_key,window_started,request_count) VALUES (?,UTC_TIMESTAMP(),1)
    ON DUPLICATE KEY UPDATE request_count=IF(window_started<UTC_TIMESTAMP()-INTERVAL 1 MINUTE,1,request_count+1),
    window_started=IF(window_started<UTC_TIMESTAMP()-INTERVAL 1 MINUTE,UTC_TIMESTAMP(),window_started)')->execute([$rateKey]);
$limit = $pdo->prepare('SELECT request_count FROM api_rate_limits WHERE rate_key=?');
$limit->execute([$rateKey]);
if ((int) $limit->fetchColumn() > 60) jsonResponse(['ok' => false], 429);

try {
    $read = $pdo->prepare('SELECT ready_at, low_review, high_review FROM chat_year_reviews
        WHERE year=2026 AND user_low=? AND user_high=?');
} catch (PDOException $error) {
    if ($error->getCode() !== '42S02') throw $error;
    require __DIR__ . '/migrations/20261129_chat_year_reviews.php';
    $read = $pdo->prepare('SELECT ready_at, low_review, high_review FROM chat_year_reviews
        WHERE year=2026 AND user_low=? AND user_high=?');
}

$results = [];
$writes = [];
foreach ($peers as [$peer, $snapshot]) {
    $low = min($userId, $peer);
    $high = max($userId, $peer);
    $own = $userId === $low ? 'low_review' : 'high_review';
    $other = $userId === $low ? 'high_review' : 'low_review';
    if ($snapshot !== null) {
        $writes[$own] ??= $pdo->prepare("INSERT INTO chat_year_reviews (year,user_low,user_high,ready_at,$own)
            VALUES (2026,?,?,UNIX_TIMESTAMP(),?) ON DUPLICATE KEY UPDATE
            $own=IF(JSON_LENGTH($own)=15 AND JSON_LENGTH(VALUES($own))=14,$own,VALUES($own))");
        $writes[$own]->execute([$low, $high, json_encode($snapshot, JSON_THROW_ON_ERROR)]);
    }
    $read->execute([$low, $high]);
    if ($shared = $read->fetch()) {
        $otherReview = json_decode((string) $shared[$other], true);
        $ownReview = json_decode((string) $shared[$own], true);
        $remote = $otherReview !== null && (!$revised || ($otherReview[14] ?? null) === 2);
        $review = $remote ? $otherReview : $ownReview;
        if ($review !== null && (!$revised || ($review[14] ?? null) === 2)) {
            $results[$peer] = [(int) $shared['ready_at'], $remote, $revised ? $review : array_slice($review, 0, 14)];
        }
    }
}
jsonResponse(['ok' => true, 'reviews' => (object) $results]);
