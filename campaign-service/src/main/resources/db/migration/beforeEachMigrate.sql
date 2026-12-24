-- A migration that cannot get its lock gives up. If it waited, every request behind it would wait as well.
-- Flyway recommends afterConnect for such settings, but runs that on another connection than the migrations.
SET lock_timeout = '5s';
