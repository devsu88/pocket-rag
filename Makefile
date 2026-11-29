.PHONY: build test lint check clean

build:
	./gradlew assembleDebug

test:
	./gradlew testDebugUnitTest

lint:
	./gradlew lintDebug

check: build test lint

clean:
	./gradlew clean
