#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE="$SCRIPT_DIR/docker-compose.yml"
ENV_FILE="$SCRIPT_DIR/.env"

# Auto-load .env
if [ -f "$ENV_FILE" ]; then
    set -a
    # shellcheck disable=SC1090
    source "$ENV_FILE"
    set +a
else
    echo "[Kuleana] Warning: .env not found at $ENV_FILE. Copy .env.example to .env first."
fi

ACTION="up"
NO_BUILD=false
INCLUDE_SHELVED=false
COMPOSE_ARGS=(-f "$COMPOSE_FILE")

for arg in "$@"; do
    case "$arg" in
        --down|-d|down|--stop|stop)
            ACTION="down"
            ;;
        --logs|-l|logs)
            ACTION="logs"
            ;;
        --status|-s|status)
            ACTION="status"
            ;;
        --no-build)
            NO_BUILD=true
            ;;
        --local-db)
            COMPOSE_ARGS+=(--profile local-db)
            ;;
        --include-shelved)
            INCLUDE_SHELVED=true
            COMPOSE_ARGS+=(--profile shelved)
            ;;
        *)
            echo "Unknown option: $arg" >&2
            echo "Usage: $0 [--no-build] [--local-db] [--include-shelved] [up|down|logs|status]" >&2
            exit 1
            ;;
    esac
done

case "$ACTION" in
    down)
        echo -e "\033[1;33m[Kuleana] Stopping and removing containers...\033[0m"
        docker compose -f "$COMPOSE_FILE" --profile local-db --profile shelved down
        echo -e "\033[1;32m[Kuleana] All local containers stopped.\033[0m"
        exit 0
        ;;
    logs)
        echo -e "\033[1;36m[Kuleana] Streaming container logs (Ctrl+C to exit)...\033[0m"
        docker compose "${COMPOSE_ARGS[@]}" logs -f
        exit 0
        ;;
    status)
        echo -e "\033[1;36m=== Kuleana Local Docker Status (Wave 1 Active) ===\033[0m"
        docker compose "${COMPOSE_ARGS[@]}" ps
        echo -e "\nChecking backend health endpoints..."
        BACKENDS=("auth-service:8081" "tracker-service:8082")
        if [ "$INCLUDE_SHELVED" = true ]; then
            BACKENDS+=("assets-service:8083" "intake-service:8084" "ringside-service:8085")
        fi
        for svc in "${BACKENDS[@]}"; do
            name="${svc%%:*}"
            port="${svc##*:}"
            printf "  %-18s (%s): " "$name" "$port"
            curl -sf "http://localhost:${port}/actuator/health" || echo "OFFLINE / STARTING"
            echo ""
        done
        echo "Checking gateway & frontend UI endpoints..."
        FRONTENDS=("local-gateway:8080:/access/" "kule-admin:3000:/" "kule-tracker:3001:/")
        if [ "$INCLUDE_SHELVED" = true ]; then
            FRONTENDS+=("kule-assets:3002:/" "intake:3003:/" "ringside:3004:/")
        fi
        for ui in "${FRONTENDS[@]}"; do
            IFS=':' read -r name port path <<< "$ui"
            printf "  %-18s (%s): " "$name" "$port"
            if curl -sf -o /dev/null "http://localhost:${port}${path}"; then
                echo "UP"
            else
                echo "OFFLINE / STARTING"
            fi
        done
        exit 0
        ;;
esac

echo -e "\033[1;36m===============================================\033[0m"
echo -e "\033[1;36m   Kuleana Systems - Local Docker Deployer    \033[0m"
echo -e "\033[1;36m===============================================\033[0m\n"

if [ "$NO_BUILD" = false ]; then
    cd "$SCRIPT_DIR"
    if [ "$INCLUDE_SHELVED" = true ]; then
        echo -e "\033[1;33m[1/2] Building all 5 Backend Executable JARs (Wave 1 + Shelved, Java 25)...\033[0m"
        ./gradlew \
            :services:auth-service:bootJar \
            :services:tracker-service:bootJar \
            :services:assets-service:bootJar \
            :services:intake-service:bootJar \
            :services:ringside-service:bootJar \
            -x test
    else
        echo -e "\033[1;33m[1/2] Building Wave 1 Backend Executable JARs (auth-service, tracker-service, Java 25)...\033[0m"
        ./gradlew \
            :services:auth-service:bootJar \
            :services:tracker-service:bootJar \
            -x test
    fi
fi

echo -e "\n\033[1;33m[2/2] Building and starting Docker containers (frontend apps build in multi-stage Docker)...\033[0m"
cd "$SCRIPT_DIR"
docker compose "${COMPOSE_ARGS[@]}" up -d --build

echo -e "\n\033[1;32m===============================================\033[0m"
echo -e "\033[1;32m   Deployment Complete! Wave 1 services up.   \033[0m"
echo -e "\033[1;32m===============================================\033[0m"
echo -e "  - Local Gateway (Access):  \033[1;36mhttp://localhost:8080/access\033[0m"
echo -e "  - Local Gateway (Tracker): \033[1;36mhttp://localhost:8080/tracker\033[0m"
echo -e "  - Kuleana Admin UI:        \033[1;36mhttp://localhost:3000\033[0m"
echo -e "  - Kuleana Tracker UI:      \033[1;36mhttp://localhost:3001\033[0m"
echo -e "  - Auth Service API:        \033[1;36mhttp://localhost:8081\033[0m"
echo -e "  - Tracker Service API:     \033[1;36mhttp://localhost:8082\033[0m"
if [ "$INCLUDE_SHELVED" = true ]; then
    echo -e "  - [Shelved] Assets UI:     \033[0;36mhttp://localhost:3002\033[0m"
    echo -e "  - [Shelved] Intake UI:     \033[0;36mhttp://localhost:3003\033[0m"
    echo -e "  - [Shelved] Ringside UI:   \033[0;36mhttp://localhost:3004\033[0m"
    echo -e "  - [Shelved] Assets API:    \033[0;36mhttp://localhost:8083\033[0m"
    echo -e "  - [Shelved] Intake API:    \033[0;36mhttp://localhost:8084\033[0m"
    echo -e "  - [Shelved] Ringside API:  \033[0;36mhttp://localhost:8085\033[0m"
fi
echo -e "\nCommands:"
echo -e "  ./deploy-local.sh logs             # View live logs"
echo -e "  ./deploy-local.sh status           # Health checks"
echo -e "  ./deploy-local.sh --include-shelved # Also start shelved Wave 2+ services"
echo -e "  ./deploy-local.sh down             # Stop all containers\n"
