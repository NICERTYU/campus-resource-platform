#!/usr/bin/env bash
# SSH stdin script. Deploys the exact images tested in CI; no remote compilation.
set -euo pipefail
deploy_root="${1:?}"; revision="${2:?}"; env_file="${3:?}"; project="${4:?}"
[[ "$deploy_root" == /* && "$env_file" == /* && "$revision" =~ ^[0-9a-f]{40}$ ]] || exit 2
[[ "$project" == campus-test || "$project" == campus-prod ]] || exit 2
phase='acquire deployment lock'
trap 'result=$?; rm -f "${backup_file:+$backup_file.tmp}"; printf "[deploy] FAILED: %s (exit %s)\n" "$phase" "$result" >&2; exit "$result"' ERR
echo '[deploy] Waiting for deployment lock (limit 180s)'
mkdir -p "$deploy_root/releases" "$deploy_root/locks"
exec 9>"$deploy_root/locks/release-images.lock"
flock -w 180 9
exec 8>"$deploy_root/locks/$project.lock"
flock -w 180 8
release_dir="$deploy_root/releases/$revision"
mkdir -p "$release_dir"
phase='extract verified source'
echo '[deploy] Extracting verified source (limit 30s)'
timeout --signal=TERM --kill-after=10s 30s tar -xzf "incoming/source-$revision.tar.gz" -C "$release_dir" </dev/null
phase='load verified Docker images'
echo '[deploy] Loading verified Docker images (limit 300s)'
timeout --signal=TERM --kill-after=10s 300s bash -o pipefail -c 'gzip -dc "$1" | docker load' _ "incoming/images-$revision.tar.gz" </dev/null
current_file="$deploy_root/$project.current"
if [[ "$project" == campus-prod ]]; then
  if [[ -f "$current_file" ]]; then
    previous_installed="$(<"$current_file")"
    previous_compose_file="$deploy_root/releases/$previous_installed/deploy/compose.yml"
    if [[ "$previous_installed" =~ ^[0-9a-f]{40}$ && -f "$previous_compose_file" ]]; then
      phase='pre-release production database backup'
      echo '[deploy] Backing up campus-prod database before migration/startup (limit 120s)'
      mkdir -p "$deploy_root/backups"
      chmod 700 "$deploy_root/backups"
      backup_stamp="$(date -u +%Y%m%dT%H%M%SZ)"
      backup_file="$deploy_root/backups/campus-prod-$backup_stamp-before-${revision:0:12}.dump"
      previous_compose=(docker compose --env-file "$env_file" -p "$project" -f "$previous_compose_file")
      install -m 600 /dev/null "$backup_file.tmp"
      BUILD_COMMIT="$previous_installed" timeout --signal=TERM --kill-after=10s 120s \
        "${previous_compose[@]}" exec -T --interactive=false db \
        env PGCONNECT_TIMEOUT=10 pg_dump -U campus_owner -d campus -Fc \
        > "$backup_file.tmp" </dev/null
      [[ -s "$backup_file.tmp" ]] || { rm -f "$backup_file.tmp"; echo '[deploy] Production backup is empty' >&2; exit 1; }
      mv "$backup_file.tmp" "$backup_file"
      echo "[deploy] Saved production database backup: $backup_file"
    else
      echo '[deploy] Existing campus-prod compose file unavailable; skipping automatic pre-release backup'
    fi
  else
    echo '[deploy] First campus-prod installation; skipping pre-release database backup'
  fi
fi
export BUILD_COMMIT="$revision"
compose=(docker compose --env-file "$env_file" -p "$project" -f "$release_dir/deploy/compose.yml")
# Keep the SSH-fed script stdin away from Compose commands.
phase='start services and wait for health'
echo '[deploy] Starting services and waiting for health (limit 210s)'
timeout --signal=TERM --kill-after=10s 210s "${compose[@]}" up -d --no-build --wait --wait-timeout 180 </dev/null
phase='resource application health'
echo '[deploy] Checking resource application health'
timeout --signal=TERM --kill-after=10s 25s "${compose[@]}" exec -T --interactive=false resource curl -fsS --connect-timeout 5 --max-time 15 http://localhost:8081/actuator/health </dev/null
phase='workflow application health'
echo '[deploy] Checking workflow application health'
timeout --signal=TERM --kill-after=10s 25s "${compose[@]}" exec -T --interactive=false workflow curl -fsS --connect-timeout 5 --max-time 15 http://localhost:8082/actuator/health </dev/null
phase='verify database migration history'
echo '[deploy] Verifying database migration history'
timeout --signal=TERM --kill-after=10s 30s "${compose[@]}" exec -T --interactive=false db \
  env PGCONNECT_TIMEOUT=10 PGOPTIONS='-c statement_timeout=15000' psql -v ON_ERROR_STOP=1 -U campus_owner -d campus -c \
  'SELECT version,description,success FROM resource.flyway_schema_history UNION ALL SELECT version,description,success FROM workflow.flyway_schema_history' \
  > "$release_dir/migrations-$project.txt.tmp" </dev/null
mv "$release_dir/migrations-$project.txt.tmp" "$release_dir/migrations-$project.txt"
phase='record completed release'
if [[ -f "$current_file" && "$(<"$current_file")" != "$revision" ]]; then
  previous_source="$current_file"
  verified_file="$deploy_root/$project.verified"
  if [[ -f "$verified_file" && "$(<"$verified_file")" != "$revision" ]]; then
    previous_source="$verified_file"
  fi
  cp "$previous_source" "$deploy_root/$project.previous.tmp"
  mv "$deploy_root/$project.previous.tmp" "$deploy_root/$project.previous"
fi
printf '%s\n' "$revision" > "$current_file.tmp"
mv "$current_file.tmp" "$current_file"
echo "Deployed $project $revision"
