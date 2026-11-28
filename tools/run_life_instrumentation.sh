#!/usr/bin/env bash
set -euo pipefail

# The current AGP path only reported the first class in a comma-separated filter.
# Run one explicit class per invocation and retain every raw device report.
evidence=life/build/verified-androidTest-results
mkdir -p "$evidence"
for class in LifePersistenceTest LifeM2PersistenceTest LifeDiagnosticsTest LifeWorldPersistenceTest LifeMailboxPersistenceTest LifeMediaPersistenceTest; do
  result=0
  ./gradlew --no-daemon :life:connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=cn.linchuan.life.$class" \
    --stacktrace --console=plain || result=$?
  mkdir -p "$evidence/$class"
  cp -R life/build/outputs/androidTest-results/. "$evidence/$class/"
  if [ "$result" -ne 0 ]; then exit "$result"; fi
done
python3 tools/verify_life_instrumentation.py "$evidence"
