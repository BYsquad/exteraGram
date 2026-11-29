<?php
declare(strict_types=1);

if (!$pdo->query("SHOW COLUMNS FROM profile_views LIKE 'id'")->fetch()) {
    try {
        $pdo->exec('ALTER TABLE profile_views DROP PRIMARY KEY,
            ADD COLUMN id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY FIRST,
            ADD INDEX profile_views_owner_viewer (owner_id,viewer_id)');
    } catch (PDOException $error) {
        // Another request may have completed the migration while this one waited for the table.
        if (!$pdo->query("SHOW COLUMNS FROM profile_views LIKE 'id'")->fetch()) throw $error;
    }
}
