#!/bin/sh
# Runs once, when the database directory is empty. The owner makes the tables and the service only uses them: whoever gets
# hold of the service's password can neither change the schema nor delete a campaign.
set -eu

psql --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
    --set owner_password="$CAMPAIGNS_DB_OWNER_PASSWORD" --set app_password="$CAMPAIGNS_DB_PASSWORD" <<'SQL'
CREATE ROLE campaigns_owner LOGIN PASSWORD :'owner_password';
CREATE ROLE campaigns_app LOGIN PASSWORD :'app_password';
CREATE DATABASE campaigns OWNER campaigns_owner;
REVOKE ALL ON DATABASE campaigns FROM PUBLIC;
GRANT CONNECT ON DATABASE campaigns TO campaigns_app;
SQL
