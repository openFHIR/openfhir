#!/usr/bin/env bash
# Replaces the commits on HEAD that origin doesn't have yet with signed copies, so that
# branches requiring signed commits accept them: used by release.yml and patch-release.yml.
#
# Usage, in a checkout of the branch to sign (or a worktree of it):
#
#   GH_TOKEN=<GitHub App installation token> GITHUB_REPOSITORY=<owner/repo> scripts/sign-commits.sh
#
# GitHub signs a commit that an App creates through its API, as long as the request names no
# author, committer or signature. Each commit is created that way, with the same message and
# files and the signed copies as parents, so the commit IDs change (tag afterwards) and the
# App becomes the author. It only works with an App token: a personal token's commits stay
# unsigned. The commits are uploaded to a temporary ref under refs/sign-commits/ first, which
# is neither a branch nor a tag, so no workflow or branch rule applies to it.
#
# Exit status: 0 signed, or nothing to sign; otherwise nothing local has changed.
set -euo pipefail

: "${GH_TOKEN:?}" "${GITHUB_REPOSITORY:?}"

# The commits to sign: those on HEAD that no origin branch or tag has, i.e. the ones the
# workflow made in this run. Parents come before their children (--topo-order --reverse), so
# by the time a commit is signed, its parents already have their signed copies.
COMMITS=$(git rev-list --reverse --topo-order HEAD --not --remotes=origin)
if [ -z "$COMMITS" ]; then
    echo "Nothing to sign: origin already has every commit on HEAD"
    exit 0
fi

# GitHub can only build a commit from files it already has. Pushing HEAD to a temporary ref
# uploads every file of the new commits in one go. The ref is named after HEAD, so runs on
# different commits never share one, and it is deleted again however the script ends.
HEAD_SHA=$(git rev-parse HEAD)
TMP_REF="refs/sign-commits/$HEAD_SHA"
cleanup() {
    git push -q origin ":$TMP_REF" || echo "warning: could not delete $TMP_REF on origin" >&2
}
git push -q origin "$HEAD_SHA:$TMP_REF"
trap cleanup EXIT

# Original commit -> its signed copy.
declare -A SIGNED
for commit in $COMMITS; do
    # Same parents as the original, except that a parent signed earlier in this run is replaced
    # by its copy. Parents origin already has stay as they are. A merge keeps both parents, in
    # their order, so it stays a merge with the same first parent.
    parents=()
    for parent in $(git rev-parse "$commit^@"); do
        parents+=("${SIGNED[$parent]:-$parent}")
    done
    # Message, files (the tree) and parents only: naming an author, committer or signature would
    # stop GitHub from signing the commit.
    request=$(jq -n \
        --arg message "$(git log -1 --format=%B "$commit")" \
        --arg tree "$(git rev-parse "$commit^{tree}")" \
        '{message: $message, tree: $tree, parents: $ARGS.positional}' \
        --args "${parents[@]}")
    response=$(gh api --method POST "repos/$GITHUB_REPOSITORY/git/commits" --input - <<<"$request")
    # GitHub creates the commit either way; an unsigned copy would be rejected by the branch
    # rule only at push time, so stop here instead.
    if [ "$(jq -r .verification.verified <<<"$response")" != true ]; then
        echo "ERROR: GitHub did not sign the copy of $commit ($(jq -r .verification.reason <<<"$response"))." >&2
        echo "Is GH_TOKEN a GitHub App installation token?" >&2
        exit 1
    fi
    SIGNED[$commit]=$(jq -r .sha <<<"$response")
    echo "signed ${commit:0:9} as ${SIGNED[$commit]:0:9}: $(git log -1 --format=%s "$commit")"
done

# The signed copies exist only on GitHub and on no ref yet. Point the temporary ref at the copy
# of HEAD (force: it is not a descendant of the original HEAD) and fetch it, which brings in all
# the copies, since each is a parent of the next.
SIGNED_HEAD=${SIGNED[$HEAD_SHA]}
gh api --method PATCH "repos/$GITHUB_REPOSITORY/git/$TMP_REF" -f sha="$SIGNED_HEAD" -F force=true >/dev/null
git fetch -q origin "$TMP_REF"
git cat-file -e "$SIGNED_HEAD^{commit}"

# Move the current branch to the signed copy. The copies have the same files as the originals,
# so a soft reset leaves the index and the working tree as they were; only the branch moves.
git reset -q --soft "$SIGNED_HEAD"
