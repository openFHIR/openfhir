#!/usr/bin/env bash
# Tests for scripts/sign-commits.sh, on throwaway git repositories (also usable by hand):
#
#   scripts/test-sign-commits.sh
#
# A bare repository stands in for GitHub, and a fake gh serves the two API calls the script
# makes on it. As GitHub does, it signs a commit (here: authors it as the app) only when the
# request names no author, committer or signature. Needs git and jq.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
FAILURES=0

# git config of its own: an identity, no signing, nothing from the user's or the runner's config
export GIT_CONFIG_GLOBAL="$WORK/gitconfig" GIT_CONFIG_NOSYSTEM=1
git config --global user.name runner
git config --global user.email runner@localhost
git config --global commit.gpgsign false
git config --global tag.gpgsign false

mkdir "$WORK/bin"
cat > "$WORK/bin/gh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
echo "$*" >> "$FAKE_GH_LOG"
[ "$1" = api ] || exit 64
shift
method=GET path="" sha=""
while [ $# -gt 0 ]; do
    case "$1" in
        --method) method=$2; shift 2 ;;
        --input) shift 2 ;;
        -f|-F) case "$2" in sha=*) sha=${2#sha=} ;; esac; shift 2 ;;
        *) path=$1; shift ;;
    esac
done
case "$method $path" in
    "POST repos/owner/repo/git/commits")
        payload=$(cat)
        if [ "${FAKE_GH_REFUSES:-}" = true ]; then echo "gh: Resource not accessible (HTTP 403)" >&2; exit 1; fi
        verified=false author=custom
        if [ "$(jq -r 'keys | join(",")' <<<"$payload")" = message,parents,tree ] && [ "${FAKE_GH_UNSIGNED:-}" != true ]; then
            verified=true author='app[bot]'
        fi
        parents=()
        for p in $(jq -r '.parents[]' <<<"$payload"); do parents+=(-p "$p"); done
        # fails, like GitHub, when the tree or a parent has not been uploaded
        new=$(jq -j .message <<<"$payload" | GIT_AUTHOR_NAME="$author" GIT_COMMITTER_NAME="$author" \
            git -C "$FAKE_GH_ORIGIN" commit-tree "$(jq -r .tree <<<"$payload")" "${parents[@]}")
        jq -n --arg sha "$new" --argjson verified "$verified" \
            '{sha: $sha, verification: {verified: $verified, reason: (if $verified then "valid" else "unsigned" end)}}'
        ;;
    "PATCH repos/owner/repo/git/refs/"*)
        ref=${path#repos/owner/repo/git/}
        git -C "$FAKE_GH_ORIGIN" rev-parse -q --verify "$ref" >/dev/null
        git -C "$FAKE_GH_ORIGIN" update-ref "$ref" "$sha"
        ;;
    *) echo "fake gh: unexpected request $method $path" >&2; exit 64 ;;
esac
EOF
chmod +x "$WORK/bin/gh"
export PATH="$WORK/bin:$PATH" GH_TOKEN=test GITHUB_REPOSITORY=owner/repo

ok() { echo "  ok   $1"; }
fail() { # with what the script printed, for a failure on CI
    echo "  FAIL $1"
    FAILURES=$((FAILURES + 1))
    if [ -s "$WORK/out" ]; then sed 's/^/       | /' "$WORK/out" | tail -25; fi
}
expect() { # <description> <command...>
    local d=$1; shift
    if "$@" >/dev/null 2>&1; then ok "$d"; else fail "$d"; fi
}

commit() { # <file> <message>
    echo "$2" >> "$1"
    git add "$1"
    git commit -qm "$2"
}

# a clone, in the current directory, of an "origin" on which main, develop and release/1.0 differ
new_repo() { # <name>
    export FAKE_GH_ORIGIN="$WORK/$1.git" FAKE_GH_LOG="$WORK/$1.gh"
    git init -q --bare -b main "$FAKE_GH_ORIGIN"
    git clone -q "$FAKE_GH_ORIGIN" "$WORK/$1" 2>/dev/null
    cd "$WORK/$1"
    commit base.txt "Base"
    git push -q origin main
    git switch -qc release/1.0
    commit fix.txt "A fix"
    git push -qu origin release/1.0
    git switch -qc develop main
    commit feature.txt "A feature"
    git push -qu origin develop
}

sign() {
    : > "$FAKE_GH_LOG"
    RC=0
    "$HERE/sign-commits.sh" > "$WORK/out" 2>&1 || RC=$?
}

origin_refs() { git -C "$FAKE_GH_ORIGIN" for-each-ref; }
rev() { git rev-parse "$1"; }
authors() { git log --format=%an "$@" | sort | uniq -c | awk '{ print $1 " " $2 }'; }

echo "scenario: the release commit of a patch release"
new_repo patch
git switch -q release/1.0
echo "1.0.1" > version.txt; git add version.txt
git commit -q -F - <<'EOF'
Release 1.0.1

With "quotes", a $variable, a back\slash and Tilen Kopač.
@not-a-file
EOF
echo log > app.log
BEFORE=$(rev HEAD) REFS=$(origin_refs)
git log -1 --format=%B > "$WORK/message"
sign
expect "exit 0" test "$RC" -eq 0
expect "the commit was replaced" test "$(rev HEAD)" != "$BEFORE"
expect "by a signed one" test "$(git log -1 --format=%an)" = 'app[bot]'
expect "same files" test "$(rev 'HEAD^{tree}')" = "$(rev "$BEFORE^{tree}")"
expect "same message" test "$(git log -1 --format=%B)" = "$(cat "$WORK/message")"
expect "same parent" test "$(rev HEAD^)" = "$(rev origin/release/1.0)"
expect "the branch moved with it" test "$(git branch --show-current)" = release/1.0
expect "the working tree is as it was" test "$(git status --porcelain)" = "?? app.log"
expect "nothing left behind on origin" test "$(origin_refs)" = "$REFS"
expect "the result can be pushed" git push -q origin release/1.0

echo "scenario: a forward-merge: a version commit and the merge, in a worktree"
new_repo forward
git switch -q --detach origin/release/1.0
commit version.txt "Set version 1.1.0-SNAPSHOT"
VERSION_COMMIT=$(rev HEAD)
git switch -q develop
git worktree add -q -b forward-merge/1.0.1 "$WORK/forward-fm" origin/develop
cd "$WORK/forward-fm"
git merge -q --no-ff -m "Merge release/1.0 (1.0.1) into develop" "$VERSION_COMMIT"
BEFORE=$(rev HEAD) REFS=$(origin_refs)
sign
expect "exit 0" test "$RC" -eq 0
expect "both commits signed" test "$(authors HEAD --not --remotes=origin)" = '2 app[bot]'
expect "still a merge of two" test "$(git rev-list --parents -1 HEAD | wc -w)" -eq 3
expect "develop is the first parent" test "$(rev HEAD^1)" = "$(rev origin/develop)"
expect "the second parent is the signed version commit" test "$(git log -1 --format=%an HEAD^2)" = 'app[bot]'
expect "which still sits on the release" test "$(rev HEAD^2^)" = "$(rev origin/release/1.0)"
expect "same files" test "$(rev 'HEAD^{tree}')" = "$(rev "$BEFORE^{tree}")"
expect "on the forward-merge branch" test "$(git branch --show-current)" = forward-merge/1.0.1
expect "clean" test -z "$(git status --porcelain)"
expect "nothing left behind on origin" test "$(origin_refs)" = "$REFS"

echo "scenario: a release from develop: the merge into main and the release commit"
new_repo release
git switch -q main
git merge -q --no-ff -m "Merge origin/develop" origin/develop
commit version.txt "Release 1.1.0"
BEFORE=$(rev HEAD)
sign
expect "exit 0" test "$RC" -eq 0
expect "both commits signed" test "$(authors HEAD --not --remotes=origin)" = '2 app[bot]'
expect "main is the merge's first parent" test "$(rev HEAD~1^1)" = "$(rev origin/main)"
expect "develop is its second" test "$(rev HEAD~1^2)" = "$(rev origin/develop)"
expect "same files" test "$(rev 'HEAD^{tree}')" = "$(rev "$BEFORE^{tree}")"

echo "scenario: GitHub does not sign"
new_repo unsigned
commit version.txt "Release 1.1.0"
BEFORE=$(rev HEAD) REFS=$(origin_refs)
FAKE_GH_UNSIGNED=true sign
expect "fails" test "$RC" -ne 0
expect "says so" grep -q "did not sign" "$WORK/out"
expect "the branch is untouched" test "$(rev HEAD)" = "$BEFORE"
expect "nothing left behind on origin" test "$(origin_refs)" = "$REFS"

echo "scenario: GitHub refuses the request"
new_repo refused
commit version.txt "Release 1.1.0"
BEFORE=$(rev HEAD) REFS=$(origin_refs)
FAKE_GH_REFUSES=true sign
expect "fails" test "$RC" -ne 0
expect "the branch is untouched" test "$(rev HEAD)" = "$BEFORE"
expect "nothing left behind on origin" test "$(origin_refs)" = "$REFS"

echo "scenario: nothing to sign"
new_repo nothing
BEFORE=$(rev HEAD)
sign
expect "exit 0" test "$RC" -eq 0
expect "no request made" test ! -s "$FAKE_GH_LOG"
expect "the branch is untouched" test "$(rev HEAD)" = "$BEFORE"

echo
if [ "$FAILURES" -gt 0 ]; then
    echo "$FAILURES check(s) failed"
    exit 1
fi
echo "all checks passed"
