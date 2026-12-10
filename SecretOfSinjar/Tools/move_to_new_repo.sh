#!/usr/bin/env bash
# Moves THE SECRET OF SINJAR (this folder) into its own repository, keeping its full history.
# Run from anywhere inside the current checkout, after the new EMPTY-or-README-only repo exists:
#   Tools/move_to_new_repo.sh https://github.com/<owner>/THE-SECRET-OF-SINJAR.git [source-branch]
# The README that GitHub created in the new repo is replaced by this project's README
# (which already contains the project description). Nothing is force-pushed.
set -euo pipefail
NEW_URL="${1:?usage: $0 <new-repo-url> [source-branch]}"
SRC_BRANCH="${2:-$(git rev-parse --abbrev-ref HEAD)}"
ROOT="$(git rev-parse --show-toplevel)"
PREFIX="$(cd "$(dirname "$0")/.." && pwd)"; PREFIX="${PREFIX#"$ROOT"/}"
cd "$ROOT"
echo "Splitting '$PREFIX' from branch '$SRC_BRANCH'..."
SPLIT=$(git subtree split --prefix="$PREFIX" "$SRC_BRANCH")
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
git clone -q "$NEW_URL" "$WORK/new"
cd "$WORK/new"
git fetch -q "$ROOT" "$SPLIT"
DEFAULT=$(git symbolic-ref --short HEAD 2>/dev/null || echo main)
if git rev-parse -q --verify HEAD >/dev/null; then
  # Keep our tree exactly; record GitHub's initial README commit as merged history.
  git merge -q --allow-unrelated-histories -s ours FETCH_HEAD -m "Import THE SECRET OF SINJAR project history" 
  git read-tree -u --reset FETCH_HEAD && git commit -q --amend --no-edit
else
  git checkout -q -b "$DEFAULT" FETCH_HEAD
fi
# Safety: refuse to push anything that looks like a secret.
if git ls-files | grep -iE '\.(keystore|jks|p12|p8|mobileprovision|pem)$|(^|/)\.env|(^|/)sinjar\.conf$'; then
  echo "Refusing: secret-like files above are tracked." >&2; exit 1
fi
git push -u origin "$DEFAULT"
echo "Done: $(git log --oneline | wc -l) commits pushed to $NEW_URL ($DEFAULT)."
