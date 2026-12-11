#!/usr/bin/env bash
# jsdiff unit tests (mocha on src/ through @babel/register).
set -euo pipefail
cd /repo
./node_modules/.bin/mocha --require @babel/register --reporter dot 'test/**/*.js'
