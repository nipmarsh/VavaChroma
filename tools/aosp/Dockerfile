# x86_64 build environment for AOSP 13 (runs under Rosetta on Apple Silicon)
FROM --platform=linux/amd64 ubuntu:22.04
ENV DEBIAN_FRONTEND=noninteractive LANG=C.UTF-8
RUN apt-get update && apt-get install -y --no-install-recommends \
    git git-lfs gnupg flex bison build-essential zip unzip curl ca-certificates zlib1g-dev \
    libc6-dev-i386 x11proto-core-dev libx11-dev lib32z1-dev libgl1-mesa-dev libxml2-utils \
    xsltproc fontconfig libncurses5 python3 python-is-python3 rsync bc cpio kmod file openssl libssl-dev \
    ccache procps pv e2fsprogs && rm -rf /var/lib/apt/lists/*
RUN curl -fsSL https://storage.googleapis.com/git-repo-downloads/repo -o /usr/local/bin/repo && chmod 755 /usr/local/bin/repo
RUN git config --system user.name "chroma-build" && git config --system user.email "build@localhost" \
 && git config --system color.ui false
WORKDIR /aosp
