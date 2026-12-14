GRADLE ?= ./gradlew
.PHONY: assemble test verify install clean agent-test agent-build integration-test release
assemble:
	$(GRADLE) assemble
test:
	$(GRADLE) test
verify:
	$(GRADLE) test verifyPluginPackage
install:
	$(GRADLE) installPlugin
clean:
	$(GRADLE) clean
agent-test:
	$(GRADLE) agentTest
agent-build:
	$(GRADLE) agentBuild
integration-test:
	$(GRADLE) integrationTest
release:
	$(GRADLE) releasePlugin
