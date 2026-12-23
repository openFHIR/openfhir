#!/usr/bin/env bash
# Builds the Docker image for one platform, starts it next to a throwaway MongoDB
# and waits until /health answers. Used by docker.yml before it pushes an image:
# the image installs whatever updates Ubuntu has published, so what is in it is
# only known once it is built. Also usable by hand.
#
# Usage:
#   scripts/smoke-test-image.sh <platform>     e.g. linux/amd64
#
# Another architecture than the machine's own needs QEMU (docker/setup-qemu-action).
# HEALTH_TIMEOUT: seconds to wait for /health (default 300, as emulation is slow).
set -euo pipefail

PLATFORM="${1:-}"
if [ -z "$PLATFORM" ]; then
    sed -n 's/^#   //p' "$0" >&2
    exit 2
fi
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-300}"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NAME="openfhir-smoke-${PLATFORM//\//-}-$$"

cleanup() {
    docker rm -fv "$NAME-app" "$NAME-mongo" >/dev/null 2>&1 || true
    docker network rm "$NAME" >/dev/null 2>&1 || true
    docker rmi "$NAME" >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker buildx build --platform "$PLATFORM" --provenance=false --sbom=false --load -t "$NAME" "$ROOT"

docker network create "$NAME" >/dev/null
docker run -d --name "$NAME-mongo" --network "$NAME" mongo:7 >/dev/null
docker run -d --name "$NAME-app" --network "$NAME" --platform "$PLATFORM" -p 127.0.0.1::8080 "$NAME" \
    "--spring.data.mongodb.uri=mongodb://$NAME-mongo:27017/openfhir" >/dev/null

DEADLINE=$((SECONDS + HEALTH_TIMEOUT))
while [ "$SECONDS" -lt "$DEADLINE" ]; do
    # no address: the container has already stopped, which is reported below
    ADDRESS="$(docker port "$NAME-app" 8080/tcp 2>/dev/null || true)"
    if [ -n "$ADDRESS" ] && curl -sf --max-time 10 "http://$ADDRESS/health" >/dev/null; then
        echo "$PLATFORM: /health answers"
        exit 0
    fi
    if [ "$(docker inspect -f '{{.State.Running}}' "$NAME-app")" != "true" ]; then
        echo "$PLATFORM: the container stopped. Its log:" >&2
        docker logs "$NAME-app" >&2
        exit 1
    fi
    sleep 2
done
echo "$PLATFORM: /health did not answer within ${HEALTH_TIMEOUT}s. The container's log:" >&2
docker logs "$NAME-app" >&2
exit 1
