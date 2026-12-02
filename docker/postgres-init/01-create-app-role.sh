#!/bin/sh
# Runs once, when the database volume is empty. Creates the role the application connects as: it owns its
# database, so Flyway can create tables and the btree_gist extension, but it is not a superuser.
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
     -v app_password="$APP_DB_PASSWORD" <<'SQL'
CREATE ROLE booking LOGIN PASSWORD :'app_password';
CREATE DATABASE booking OWNER booking;
SQL
