#!/bin/sh
# Idempotent dev setup for Kratos, run by the kratos-seed service in compose.yaml.
# Creates the dev user from seed-identity.json through the admin API, so it exists after every fresh
# start (log in as dev@cleanroom.dev / cleanroom-dev). Kratos hashes the password and marks the email
# verified. 409 means the user is already there.
set -eu

ADMIN="http://kratos:4434"

echo "Waiting for Kratos..."
until curl -sf -o /dev/null "$ADMIN/health/ready"; do sleep 1; done

status=$(curl -s -o /tmp/response -w '%{http_code}' -H 'Content-Type: application/json' \
  --data-binary @/seed-identity.json "$ADMIN/admin/identities")
case "$status" in
  201) echo "Created the dev user" ;;
  409) echo "The dev user already exists" ;;
  *) echo "Creating the dev user failed ($status):"; cat /tmp/response; echo; exit 1 ;;
esac

# Stay up and report healthy, like garage-init: Spring Boot starts compose with `up --wait`, which fails
# on any exited container that nothing depends on, and the healthcheck makes it wait for the user.
touch /tmp/ready
if [ "${KEEP_ALIVE:-true}" = "true" ]; then
  trap 'exit 0' TERM INT
  while :; do sleep 3600 & wait $!; done
fi
