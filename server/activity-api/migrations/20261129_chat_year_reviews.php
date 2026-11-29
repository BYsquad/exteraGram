<?php
declare(strict_types=1);

$pdo->exec('CREATE TABLE IF NOT EXISTS chat_year_reviews (
    year SMALLINT UNSIGNED NOT NULL,
    user_low BIGINT UNSIGNED NOT NULL,
    user_high BIGINT UNSIGNED NOT NULL,
    ready_at INT UNSIGNED NOT NULL,
    low_review JSON DEFAULT NULL,
    high_review JSON DEFAULT NULL,
    PRIMARY KEY (year, user_low, user_high)
) ENGINE=InnoDB');
