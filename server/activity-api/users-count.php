<?php
declare(strict_types=1);

require __DIR__ . '/bootstrap.php';
require __DIR__ . '/account-statistics.php';

if (($_SERVER['REQUEST_METHOD'] ?? '') !== 'GET') jsonResponse(['ok' => false], 405);
try {
    $count = accountStatisticsCount(db());
    header('Cache-Control: public, max-age=60');
    jsonResponse(['count' => $count]);
} catch (Throwable $error) {
    error_log('BYgram account counter failure: ' . get_class($error));
    jsonResponse(['ok' => false], 503);
}
