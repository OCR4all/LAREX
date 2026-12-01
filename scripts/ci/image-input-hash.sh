#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: $0 <backend|frontend|docs>" >&2
  exit 2
fi

repository_root="$(git rev-parse --show-toplevel)"
cd "$repository_root"

case "$1" in
  backend)
    paths=(backend)
    ;;
  frontend)
    paths=(frontend)
    ;;
  docs)
    bundle_files=()
    while IFS= read -r file; do
      bundle_files+=("$file")
    done < <(grep -vE '^[[:space:]]*(#|$)' scripts/release/deployment-bundle-files.txt)
    paths=(
      .dockerignore
      docs
      keycloak-theme
      scripts/keycloak-theme
      scripts/release
      "${bundle_files[@]}"
    )
    ;;
  *)
    echo "unknown image: $1" >&2
    exit 2
    ;;
esac

{
  printf 'image=%s salt=%s\n' "$1" "${IMAGE_INPUTS_SALT:-}"
  git ls-tree -r HEAD -- "${paths[@]}"
} | sha256sum | cut -c1-20
