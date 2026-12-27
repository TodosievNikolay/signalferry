#!/bin/sh
# Downloads Maven for mvnw if it is not here yet, and tries again if that is refused.
#
#   scripts/fetch-maven.sh
#
# mvnw alone gives up after the first refusal. Maven Central sometimes refuses the computers of the CI (status 429),
# because they share their addresses with many others. The libraries need no help from here: Maven itself tries those
# again, and .mvn/maven.config says how often.
set -eu
cd "$(dirname -- "$0")/.."

for seconds in 10 30 60 120; do
    if sh mvnw --version > /dev/null; then
        exit 0
    fi
    echo "Maven is not here yet. The next try is in $seconds seconds." >&2
    sleep "$seconds"
done
sh mvnw --version > /dev/null
