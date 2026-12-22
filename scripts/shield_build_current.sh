#!/usr/bin/env bash
# Is the APK with this SHA-256 a build of HEAD, apart from documentation? The `new-build` probe of
# .claude/workflow.md asks this about the APK installed on the Shield.
#
#   scripts/shield_build_current.sh <apk sha256> [<build log>]
#
# The build log (default .local/shield-builds.tsv) is the one scripts/shield_build_install.sh writes: time,
# commit, package, APK SHA-256, certificate. Exit 0 when a row with this hash names a commit that differs
# from HEAD only in docs/ and in Markdown the APK does not carry: assets/ and native/usenet/licenses/ (an
# asset folder in app/build.gradle.kts) go into the APK. A row of a dirty tree never counts. The last line
# of the output is the detail the probe shows.
set -euo pipefail

apk="${1:-}"
log="${2:-.local/shield-builds.tsv}"

# The trees, not the history: a rebase merge gives the built commit a new SHA. --no-renames lists a source
# file that moved into docs/ under its old name too, and -z keeps git from quoting a path. A commit git no
# longer has makes the pipeline fail, so it is no match.
only_docs_since() {
  git diff --name-only --no-renames -z "$1" HEAD -- 2>/dev/null | {
    code=0
    while IFS= read -r -d '' path; do
      case "$path" in
        docs/*) ;;
        assets/* | */assets/* | native/usenet/licenses/*) code=1 ;;
        *.md) ;;
        *) code=1 ;;
      esac
    done
    exit "$code"
  }
}

if [[ "$apk" =~ ^[0-9a-f]{64}$ && -f "$log" ]]; then
  head="$(git rev-parse HEAD)"
  while IFS= read -r commit; do
    [[ "$commit" =~ ^[0-9a-f]{40}$ ]] || continue
    if [ "$commit" = "$head" ]; then
      echo "installed APK is a build of HEAD"
      exit 0
    fi
    if only_docs_since "$commit"; then
      echo "installed APK is a build of ${commit:0:9}; only docs changed since"
      exit 0
    fi
  done < <(awk -F'\t' -v apk="$apk" '$4 == apk { print $2 }' "$log")
fi
echo "new build needed"
exit 1
