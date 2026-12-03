# source this: toolchain for building DNS Controller (shares the Filen JDK 21 and Android SDK)
export JAVA_HOME="$HOME/.local/share/filen-jdk21"
export ANDROID_HOME="$HOME/.local/share/filen-android-sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
