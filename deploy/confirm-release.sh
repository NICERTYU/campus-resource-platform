#!/usr/bin/env bash
# Runs on the deployment host after the runner has checked the public endpoint.
set -euo pipefail
deploy_root="${1:?}"; project="${2:?}"; revision="${3:?}"
[[ "$deploy_root" == /* && "$revision" =~ ^[0-9a-f]{40}$ ]] || exit 2
[[ "$project" == campus-test || "$project" == campus-prod ]] || exit 2
exec 9>"$deploy_root/locks/release-images.lock"
flock -w 180 9
if [[ ! -f "$deploy_root/$project.current" || "$(<"$deploy_root/$project.current")" != "$revision" ]]; then
  echo '[deploy] Installed version changed during public verification; skipping confirmation and cleanup' >&2
  exit 1
fi

verified_file="$deploy_root/$project.verified"
printf '%s\n' "$revision" > "$verified_file.tmp"
mv "$verified_file.tmp" "$verified_file"
printf '[deploy] Public endpoint verified for %s %s\n' "$project" "$revision"

if ! python3 - "$deploy_root" "$revision" <<'PYTHON'
from pathlib import Path
import re
import shutil
import subprocess
import sys

root = Path(sys.argv[1])
confirmed_revision = sys.argv[2]
environments = ("campus-test", "campus-prod")
repositories = {"campus-resource", "campus-workflow", "campus-web"}
keep_releases = 5
keep_backups = 10
revision_pattern = re.compile(r"[0-9a-f]{40}")
archive_pattern = re.compile(r"^(?:source|images)-([0-9a-f]{40})\.tar\.gz$")


def docker_lines(*args):
    return subprocess.check_output(["docker", *args], text=True).splitlines()


protected = set()
for environment in environments:
    for marker in ("current", "previous", "verified"):
        path = root / f"{environment}.{marker}"
        if path.is_file():
            revision = path.read_text().strip()
            if not revision_pattern.fullmatch(revision):
                sys.exit(f"[deploy] Invalid release marker {path}; skipping image cleanup")
            protected.add(revision)

containers = docker_lines("ps", "-aq")
used_ids = set(docker_lines("container", "inspect", "--format", "{{.Image}}", *containers)) if containers else set()

# Group only exact commit tags with a successful installation record on this host.
images = {}
installed_at = {}
for row in docker_lines("image", "ls", "--no-trunc", "--format", "{{.Repository}} {{.Tag}} {{.ID}}"):
    repository, revision, image_id = row.split()
    if repository not in repositories or not revision_pattern.fullmatch(revision):
        continue
    records = [root / "releases" / revision / f"migrations-{env}.txt" for env in environments]
    times = [record.stat().st_mtime_ns for record in records if record.is_file()]
    if not times:
        continue
    installed_at[revision] = max(times)
    images.setdefault(revision, []).append(f"{repository}:{revision}")
    if image_id in used_ids:
        protected.add(revision)

retained = protected.intersection(images)
for revision in sorted(images, key=lambda item: (installed_at[item], item), reverse=True):
    if len(retained) >= keep_releases:
        break
    retained.add(revision)
print(f"[deploy] Retaining {len(retained)} managed release versions (target: {keep_releases})", flush=True)

failed = False
failed_revisions = set()
for revision, tags in images.items():
    if revision in retained:
        continue
    for tag in tags:
        if subprocess.run(["docker", "image", "rm", tag], check=False).returncode:
            print(f"[deploy] Could not remove old image {tag}", file=sys.stderr)
            failed = True
            failed_revisions.add(revision)

# Prune old release directories whose versions are neither retained nor protected.
releases_dir = root / "releases"
kept_dirs = retained | protected
if releases_dir.is_dir():
    for entry in sorted(releases_dir.iterdir()):
        if not entry.is_dir() or not revision_pattern.fullmatch(entry.name):
            continue
        if entry.name in kept_dirs or entry.name in failed_revisions:
            continue
        if not any((entry / f"migrations-{env}.txt").is_file() for env in environments):
            continue
        try:
            shutil.rmtree(entry)
        except OSError as error:
            print(f"[deploy] Could not remove old release directory {entry}: {error}", file=sys.stderr)
            failed = True

# Remove uploaded release archives already installed and verified, or belonging to pruned versions.
incoming_dir = Path.cwd() / "incoming"
if incoming_dir.is_dir():
    for entry in sorted(incoming_dir.iterdir()):
        match = archive_pattern.fullmatch(entry.name)
        if not match or not entry.is_file():
            continue
        archive_rev = match.group(1)
        if archive_rev == confirmed_revision or (archive_rev not in kept_dirs and archive_rev not in failed_revisions):
            try:
                entry.unlink()
            except OSError as error:
                print(f"[deploy] Could not remove uploaded archive {entry}: {error}", file=sys.stderr)
                failed = True

# Keep the most recent production database backups while preventing unbounded disk growth.
backups_dir = root / "backups"
if backups_dir.is_dir():
    dumps = sorted(
        (entry for entry in backups_dir.iterdir()
         if entry.is_file() and entry.name.startswith("campus-prod-") and entry.name.endswith(".dump")),
        key=lambda item: (item.stat().st_mtime_ns, item.name),
        reverse=True,
    )
    for stale in dumps[keep_backups:]:
        try:
            stale.unlink()
        except OSError as error:
            print(f"[deploy] Could not remove old backup {stale}: {error}", file=sys.stderr)
            failed = True

sys.exit(1 if failed else 0)
PYTHON
then
  echo '::warning::Some old images or release files could not be cleaned. Check the deployment log.' >&2
fi
