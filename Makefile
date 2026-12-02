.PHONY: build test lint check release-bundle clean

build:
	./gradlew assemblePlayDebug assembleSideloadDebug

test:
	./gradlew testPlayDebugUnitTest testSideloadDebugUnitTest

lint:
	./gradlew lintPlayDebug lintPlayRelease

release-bundle:
	./gradlew bundlePlayRelease

check: build test lint

clean:
	./gradlew clean
