#!/usr/bin/env bash
# One-off helper: commit the site and push it to GitHub using the locally stored git credentials.
set -u
cd /c/Users/Visha/openslash || exit 1

git init -b main -q 2>/dev/null
git add -A
git -c core.safecrlf=false commit -q -m "OpenSlash website: premium single-page site with live 3D ring (black + titanium finishes), contact page, Vercel config" 2>&1 | tail -2
echo "--- local commit:"
git log --oneline | head -1
git ls-files | wc -l

git remote remove origin 2>/dev/null
git remote add origin https://github.com/vishalsaraswat07/Openslash.git

cred=$(printf "protocol=https\nhost=github.com\npath=vishalsaraswat07/Openslash\n\n" | git credential fill 2>/dev/null)
t=$(echo "$cred" | grep '^password=' | head -1 | cut -d= -f2-)
if [ -z "$t" ]; then echo "NO_GITHUB_TOKEN_IN_STORE"; exit 1; fi
auth="AUTHORIZATION: basic $(printf 'x-access-token:%s' "$t" | base64 -w0)"

echo "--- remote heads:"
git -c http.https://github.com/.extraheader="$auth" ls-remote --heads origin 2>&1 | head -5

echo "--- pushing main:"
git -c http.https://github.com/.extraheader="$auth" push -u origin main 2>&1 | tail -12
echo "--- push exit: $?"
git -c http.https://github.com/.extraheader="$auth" ls-remote --heads origin 2>&1 | head -3
