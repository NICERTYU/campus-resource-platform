#!/usr/bin/env bash
set -euo pipefail
deploy_root="${1:?Usage: rollback.sh DEPLOY_ROOT ENV_FILE PROJECT PREVIOUS_COMMIT [SMOKE_URL]}"
env_file="${2:?}"; project="${3:?}"; revision="${4:?}"; smoke_url="${5:-}"
[[ "$deploy_root" == /* && "$env_file" == /* && "$revision" =~ ^[0-9a-f]{40}$ ]] || exit 2
[[ "$project" == campus-test || "$project" == campus-prod ]] || exit 2
[[ -f "$env_file" ]] || { echo "[rollback] Missing env file: $env_file" >&2; exit 2; }
compose_file="$deploy_root/releases/$revision/deploy/compose.yml"
[[ -f "$compose_file" ]] || { echo "[rollback] Missing release compose file: $compose_file" >&2; exit 2; }
if [[ -n "$smoke_url" && "$smoke_url" != https://* ]]; then
  echo '[rollback] SMOKE_URL must use HTTPS' >&2
  exit 2
fi
echo '仅回退应用制品。运行前按部署文档确认数据库迁移与旧应用兼容，破坏性变更须从备份恢复。'
mkdir -p "$deploy_root/locks"
exec 9>"$deploy_root/locks/release-images.lock"
flock -w 180 9
exec 8>"$deploy_root/locks/$project.lock"
flock -w 180 8
export BUILD_COMMIT="$revision"
compose=(docker compose --env-file "$env_file" -p "$project" -f "$compose_file")
"${compose[@]}" up -d --no-build --pull never --wait --wait-timeout 180 </dev/null
echo '[rollback] Checking resource application health'
timeout --signal=TERM --kill-after=10s 25s "${compose[@]}" exec -T --interactive=false resource curl -fsS --connect-timeout 5 --max-time 15 http://localhost:8081/actuator/health </dev/null
echo '[rollback] Checking workflow application health'
timeout --signal=TERM --kill-after=10s 25s "${compose[@]}" exec -T --interactive=false workflow curl -fsS --connect-timeout 5 --max-time 15 http://localhost:8082/actuator/health </dev/null
current_file="$deploy_root/$project.current"
if [[ -f "$current_file" && "$(<"$current_file")" != "$revision" ]]; then
  cp "$current_file" "$deploy_root/$project.previous.tmp"
  mv "$deploy_root/$project.previous.tmp" "$deploy_root/$project.previous"
fi
printf '%s\n' "$revision" > "$current_file.tmp"
mv "$current_file.tmp" "$current_file"
if [[ -n "$smoke_url" ]]; then
  echo '[rollback] Verifying public HTTPS endpoint'
  bash "$(dirname "$0")/smoke-release.sh" "$smoke_url"
  verified_file="$deploy_root/$project.verified"
  printf '%s\n' "$revision" > "$verified_file.tmp"
  mv "$verified_file.tmp" "$verified_file"
fi
echo "Rolled back $project to $revision"
