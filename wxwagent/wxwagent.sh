#!/bin/bash
cd "$(dirname "$0")" || exit 1
"env/jdk-21.0.11/bin/java" -jar "env/wxwagent.jar"
