# Build-Umgebung für Release-APKs – entspricht dem F-Droid-Buildserver (Debian Bookworm, OpenJDK 17).
# Release-APKs werden immer hier gebaut, nicht direkt unter Windows: R8 schreibt einige Dateien
# (META-INF/services) mit dem Zeilenende des Betriebssystems, ein Windows-Build wiche deshalb vom
# F-Droid-Build ab. Siehe docs/RELEASE.md.
FROM debian:bookworm
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless wget unzip ca-certificates git \
 && rm -rf /var/lib/apt/lists/*
ENV ANDROID_HOME=/opt/android-sdk
RUN mkdir -p $ANDROID_HOME/cmdline-tools && cd /tmp \
 && wget -q https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip \
 && unzip -q commandlinetools-linux-*.zip && mv cmdline-tools $ANDROID_HOME/cmdline-tools/latest && rm *.zip
RUN yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null \
 && $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-35" "build-tools;34.0.0" "platform-tools" >/dev/null
WORKDIR /build
