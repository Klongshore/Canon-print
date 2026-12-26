#!/bin/bash
# Puts the files in $1 on the throwaway branch $2.
set -e
cd "$1"
git init -q -b "$2"; git config user.name ci; git config user.email ci@localhost
echo "$GITHUB_SHA" > commit.txt; git add -A; git commit -qm "Output of $GITHUB_SHA"
git push -qf "https://x-access-token:$GH_TOKEN@github.com/$GITHUB_REPOSITORY" "$2"
