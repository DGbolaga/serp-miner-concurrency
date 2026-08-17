#!/usr/bin/env bash
# Compiles and starts serp-miner on port 8080.
set -euo pipefail

cd "$(dirname "$0")"

MVN=${MVN:-mvn}
command -v "$MVN" >/dev/null || { echo "Maven not found. Install it or set MVN=/path/to/mvn"; exit 1; }

echo "Building…"
"$MVN" -q clean package -DskipTests

PORT=${PORT:-8080}
echo
echo "  serp-miner starting on http://localhost:$PORT"
echo

PORT="$PORT" java -jar target/serp-miner.jar
