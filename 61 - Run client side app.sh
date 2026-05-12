#!/usr/bin/bash
#
# Start the MFlix Next.js client.
# Settings are read from ../properties.ini.
#

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
source "${SCRIPT_DIR}/properties.ini"

APP_DIR="${SCRIPT_DIR}/40 - MFlix atop YB and JSONB/sample-app-java-mflix/client"

export API_URL="http://127.0.0.1:${APP_PORT}"

echo "Starting MFlix client ..."
echo "  Client  : http://${MONGODB_HOST}:${CLIENT_PORT}"
echo "  Server  : ${API_URL}"
echo "  Browser : same-origin /api proxy"
echo ""

cd "${APP_DIR}"

# Install dependencies if needed
if [ ! -d "node_modules" ]; then
  echo "Installing dependencies ..."
  npm install
fi

./node_modules/.bin/next dev --turbopack --hostname 0.0.0.0 --port "${CLIENT_PORT}" 2>&1 | while IFS= read -r line; do
    printf '%s\n' "$line"
    if [[ "$line" == *"Compiled /movies"* ]]; then
        echo ""
        echo "Ready to serve Web pages."
    fi
done
