#!/usr/bin/bash
#
# Start the MFlix Spring Boot server against the MongoDB target.
# Settings are read from properties.ini.
#

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROPERTIES_FILE="${SCRIPT_DIR}/properties.ini"

if [[ ! -f "${PROPERTIES_FILE}" ]]; then
  echo "Missing properties file: ${PROPERTIES_FILE}" >&2
  exit 1
fi

get_property() {
  local key="$1"
  awk -F= -v key="${key}" '
    $0 !~ /^[[:space:]]*#/ && $1 == key {
      sub(/^[^=]*=/, "")
      print
      exit
    }
  ' "${PROPERTIES_FILE}"
}

MONGODB_HOST="$(get_property MONGODB_HOST)"
MONGODB_PORT="$(get_property MONGODB_PORT)"
MONGODB_NAME="$(get_property MONGODB_NAME)"
APP_PORT="$(get_property APP_PORT)"
CLIENT_PORT="$(get_property CLIENT_PORT)"
OPENAI_API_KEY="$(get_property OPENAI_API_KEY)"
MODEL_EMBEDDING="$(get_property MODEL_EMBEDDING)"

APP_DIR="${SCRIPT_DIR}/40 - MFlix atop YB and JSONB/sample-app-java-mflix/server"

export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64
export MONGODB_URI="mongodb://${MONGODB_HOST}:${MONGODB_PORT}/${MONGODB_NAME}"
export SPRING_DATA_MONGODB_DATABASE="${MONGODB_NAME}"
export PORT=${APP_PORT}
CLIENT_IP="$(hostname -I 2>/dev/null | awk '{print $1}')"
export CORS_ORIGINS="http://localhost:${CLIENT_PORT},http://127.0.0.1:${CLIENT_PORT},http://${MONGODB_HOST}:${CLIENT_PORT}"
if [ -n "${CLIENT_IP}" ]; then
  export CORS_ORIGINS="${CORS_ORIGINS},http://${CLIENT_IP}:${CLIENT_PORT}"
fi
export OPENAI_API_KEY="${OPENAI_API_KEY}"
export OPENAI_EMBEDDING_MODEL="${MODEL_EMBEDDING}"

echo "Starting MFlix server ..."
echo "  MongoDB : ${MONGODB_URI}"
echo "  Database: ${MONGODB_NAME}"
echo "  Server  : http://${MONGODB_HOST}:${PORT}"
echo "  Swagger : http://${MONGODB_HOST}:${PORT}/swagger-ui.html"
echo "  Client  : http://${MONGODB_HOST}:${CLIENT_PORT}"
echo "  CORS    : ${CORS_ORIGINS}"
echo ""

cd "${APP_DIR}"
./mvnw spring-boot:run 2>&1 | while IFS= read -r line; do
    printf '%s\n' "$line"
    if [[ "$line" == *"Started SampleMflixApplication"* ]]; then
        echo ""
        echo "Ready to start client side application."
    fi
done
