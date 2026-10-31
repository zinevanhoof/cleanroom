#!/bin/sh
# Idempotent dev setup for Garage, run by the garage-init service in compose.yaml.
# Garage itself creates the default key and the "uploads" bucket (--default-bucket). This script adds
# the other buckets, grants the default key on them, and allows the frontend to PUT to "uploads"
# directly from the browser (presigned URLs).
#   uploads  original uploaded files only
#   lake     DuckLake parquet data (all versions)
#   exports  cleaned data exports
set -eu

ADMIN="http://garage:3903"
S3="http://garage:3900"
AUTH="Authorization: Bearer ${GARAGE_ADMIN_TOKEN}"

echo "Waiting for Garage..."
until curl -sf -H "$AUTH" "$ADMIN/v2/GetBucketInfo?globalAlias=uploads" >/dev/null; do sleep 1; done

for bucket in lake exports; do
  info=$(curl -s -H "$AUTH" "$ADMIN/v2/GetBucketInfo?globalAlias=$bucket")
  case "$info" in
    *NoSuchBucket*)
      echo "Creating bucket $bucket"
      info=$(curl -sf -H "$AUTH" -H 'Content-Type: application/json' \
        -d "{\"globalAlias\":\"$bucket\"}" "$ADMIN/v2/CreateBucket")
      ;;
  esac
  id=$(printf '%s\n' "$info" | sed -n 's/.*"id": *"\([0-9a-f]*\)".*/\1/p' | head -n 1)
  curl -sf -o /dev/null -H "$AUTH" -H 'Content-Type: application/json' \
    -d "{\"bucketId\":\"$id\",\"accessKeyId\":\"${GARAGE_DEFAULT_ACCESS_KEY}\",\"permissions\":{\"read\":true,\"write\":true,\"owner\":true}}" \
    "$ADMIN/v2/AllowBucketKey"
done

echo "Setting CORS on uploads for ${CORS_ORIGIN}"
curl -sf -o /dev/null --aws-sigv4 "aws:amz:garage:s3" \
  --user "${GARAGE_DEFAULT_ACCESS_KEY}:${GARAGE_DEFAULT_SECRET_KEY}" \
  -X PUT "$S3/uploads?cors" -H 'Content-Type: application/xml' --data-binary @- <<XML
<CORSConfiguration>
  <CORSRule>
    <AllowedOrigin>${CORS_ORIGIN}</AllowedOrigin>
    <AllowedMethod>PUT</AllowedMethod>
    <AllowedMethod>GET</AllowedMethod>
    <AllowedMethod>HEAD</AllowedMethod>
    <AllowedHeader>*</AllowedHeader>
    <ExposeHeader>ETag</ExposeHeader>
    <MaxAgeSeconds>3600</MaxAgeSeconds>
  </CORSRule>
</CORSConfiguration>
XML

echo "Garage ready: buckets uploads, lake, exports"

# Stay up and report healthy: Spring Boot starts compose with `up --wait`, which fails on any exited
# container that nothing depends on, and the healthcheck makes it wait until the buckets exist.
# `docker compose run --rm garage-init` (manual rerun) skips this with KEEP_ALIVE=false.
touch /tmp/ready
if [ "${KEEP_ALIVE:-true}" = "true" ]; then
  trap 'exit 0' TERM INT
  while :; do sleep 3600 & wait $!; done
fi
