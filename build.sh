#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

LIB="lib/javassist.jar"
if [ ! -f "$LIB" ]; then
  echo "[build] downloading javassist..."
  mkdir -p lib
  VER=$(curl -fsSL https://repo1.maven.org/maven2/org/javassist/javassist/maven-metadata.xml \
        | sed -n 's/.*<release>\([^<]*\)<\/release>.*/\1/p' | head -n 1)
  [ -n "$VER" ] || VER="3.30.2-GA"
  curl -fsSL -o "$LIB" "https://repo1.maven.org/maven2/org/javassist/javassist/${VER}/javassist-${VER}.jar"
  echo "[build] javassist ${VER}"
fi

rm -rf build dist
mkdir -p build/monitor build/agent build/jassist build/test dist/jfluxengine/demo dist/jfluxengine/source/lib

echo "[build] compiling monitor"
javac --release 11 -encoding UTF-8 -d build/monitor $(find src/monitor -name '*.java')

echo "[build] compiling agent"
javac --release 11 -encoding UTF-8 -cp "$LIB" -d build/agent $(find src/agent -name '*.java')

cat > build/agent.mf <<'EOF'
Manifest-Version: 1.0
Premain-Class: jfe.agent.Agent
Can-Retransform-Classes: true
Boot-Class-Path: jfluxengine-agent.jar
EOF

cat > build/monitor.mf <<'EOF'
Manifest-Version: 1.0
Main-Class: jfe.Monitor
EOF

echo "[build] unpacking javassist (shading)"
JABS=$(readlink -f "$LIB")
(cd build/jassist && jar xf "$JABS")
rm -rf build/jassist/META-INF build/jassist/module-info.class

echo "[build] building jars"
cp start stop start.bat stop.bat README.md dist/jfluxengine/
jar cfm dist/jfluxengine/jfluxengine-agent.jar build/agent.mf -C build/agent . -C build/jassist .
jar cfm dist/jfluxengine/jfluxengine.jar build/monitor.mf -C build/monitor .

echo "[build] demo jar"
javac --release 11 -encoding UTF-8 -d build/test test/TestMal.java
cat > build/test.mf <<'EOF'
Manifest-Version: 1.0
Main-Class: TestMal
EOF
jar cfm dist/jfluxengine/demo/TestMal.jar build/test.mf -C build/test .

echo "[build] packing sources"
cp -r src dist/jfluxengine/source/src
cp build.sh dist/jfluxengine/source/
cp "$LIB" dist/jfluxengine/source/lib/javassist.jar
cp test/TestMal.java dist/jfluxengine/source/
chmod +x dist/jfluxengine/start dist/jfluxengine/stop

echo "[build] done: dist/jfluxengine"
