<?php
declare(strict_types=1);

const STATISTICS_ACCOUNTS = " FROM users u WHERE NOT EXISTS (
    SELECT 1 FROM app_settings s WHERE s.setting_key = CONCAT('metrics_optout_', u.telegram_id)
)";

function accountStatisticsCount(PDO $pdo): int {
    return (int) $pdo->query('SELECT COUNT(*)' . STATISTICS_ACCOUNTS)->fetchColumn();
}

function adminStatisticsAccounts(PDO $pdo, mixed $requestedPage): array {
    $total = accountStatisticsCount($pdo);
    $pageSize = 40;
    $page = max(1, filter_var($requestedPage, FILTER_VALIDATE_INT) ?: 1);
    $page = min($page, max(1, (int) ceil($total / $pageSize)));
    $offset = ($page - 1) * $pageSize;
    $rows = $pdo->query("SELECT CAST(u.telegram_id AS CHAR) AS telegram_id, u.username, u.first_name, u.last_name,
        u.created_at, u.last_seen_at,
        (SELECT v.setting_value FROM app_settings v
            WHERE v.setting_key = CONCAT('metrics_settings_version_', u.telegram_id)) AS settings_version"
        . STATISTICS_ACCOUNTS . " ORDER BY u.last_seen_at DESC, u.telegram_id DESC LIMIT $pageSize OFFSET $offset")->fetchAll();
    return ['rows' => $rows, 'total' => $total, 'page' => $page, 'page_size' => $pageSize];
}

function reportAccountStatistics(PDO $pdo, int $userId, ?bool $enabled, ?int $version): void {
    $optoutKey = 'metrics_optout_' . $userId;
    $versionKey = 'metrics_settings_version_' . $userId;
    $pdo->beginTransaction();
    try {
        $account = $pdo->prepare('SELECT telegram_id FROM users WHERE telegram_id=? FOR UPDATE');
        $account->execute([$userId]);
        if ($account->fetchColumn() !== false) {
            if ($enabled === false) {
                saveAppSetting($optoutKey, '1');
                $pdo->prepare('DELETE FROM app_settings WHERE setting_key=?')->execute([$versionKey]);
            } else {
                if ($enabled === true) {
                    $pdo->prepare('DELETE FROM app_settings WHERE setting_key=?')->execute([$optoutKey]);
                }
                if ($version !== null && appSetting($optoutKey) === '') {
                    saveAppSetting($versionKey, (string) $version);
                    $pdo->prepare('UPDATE users SET last_seen_at=UTC_TIMESTAMP() WHERE telegram_id=?')->execute([$userId]);
                }
            }
        }
        $pdo->commit();
    } catch (Throwable $error) {
        $pdo->rollBack();
        throw $error;
    }
}
