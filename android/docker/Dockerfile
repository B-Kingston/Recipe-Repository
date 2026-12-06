# Android build image: JDK 21 (Ubuntu based) + Android command-line tools.
#
# The image installs the newest SDK platform that the stable Android Gradle
# plugin supports (AGP 9.5 supports API 37, whose stable minor is 37.2) and
# matching build tools.
#
# USER_ID / GROUP_ID let the container write into the bind-mounted checkout as
# the host user (uid 1000 on this machine).

FROM eclipse-temurin:21-jdk

ARG ANDROID_CMDLINE_TOOLS_VERSION=17093898
ARG ANDROID_PLATFORM=37.2
ARG ANDROID_BUILD_TOOLS=37.0.0
ARG USER_ID=1000
ARG GROUP_ID=1000

ENV DEBIAN_FRONTEND=noninteractive \
    LANG=C.UTF-8 \
    ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl unzip \
    && rm -rf /var/lib/apt/lists/*

# Command-line tools (latest) under cmdline-tools/latest, as sdkmanager expects.
RUN mkdir -p "${ANDROID_HOME}/cmdline-tools" \
    && curl -fsSL -o /tmp/cmdline-tools.zip \
        "https://dl.google.com/android/repository/commandlinetools-linux-${ANDROID_CMDLINE_TOOLS_VERSION}_latest.zip" \
    && unzip -q /tmp/cmdline-tools.zip -d /tmp/cmdline-tools \
    && mv /tmp/cmdline-tools/cmdline-tools "${ANDROID_HOME}/cmdline-tools/latest" \
    && rm -rf /tmp/cmdline-tools /tmp/cmdline-tools.zip

ENV PATH="${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

# Accept the SDK licences, then install platform tools, the platform and its
# matching build tools. Accept once more afterwards for any new licences the
# installed packages bring in.
RUN yes | sdkmanager --licenses > /dev/null \
    && sdkmanager --install \
        "platform-tools" \
        "platforms;android-${ANDROID_PLATFORM}" \
        "build-tools;${ANDROID_BUILD_TOOLS}" \
    && yes | sdkmanager --licenses > /dev/null

# Non-root build user. Re-use an existing uid/gid when the base image already
# has one (eclipse-temurin ships an `ubuntu` user with uid 1000); otherwise
# create a `builder` user. The numeric USER below keeps it working either way.
RUN set -eux; \
    if ! getent group "${GROUP_ID}" > /dev/null; then \
        groupadd --gid "${GROUP_ID}" builder; \
    fi; \
    if ! getent passwd "${USER_ID}" > /dev/null; then \
        useradd --uid "${USER_ID}" --gid "${GROUP_ID}" --create-home --shell /bin/bash builder; \
    fi; \
    mkdir -p /home/builder/.gradle /home/builder/.android; \
    chown -R "${USER_ID}:${GROUP_ID}" "${ANDROID_HOME}" /home/builder

ENV HOME=/home/builder \
    GRADLE_USER_HOME=/home/builder/.gradle \
    ANDROID_USER_HOME=/home/builder/.android

USER ${USER_ID}:${GROUP_ID}

WORKDIR /work
