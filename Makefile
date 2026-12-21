### SETUP

init:
	git config blame.ignoreRevsFile ':(optional).git-blame-ignore-revs'
	$(MAKE) install

install:
	./gradlew --console=colored :operator:quarkusBuild

### EXECUTION

run:
	./gradlew --console=colored :operator:quarkusDev

generate-jooq:
	./gradlew --console=colored :generated:jooqCodegen

# Latest PostgreSQL Version configured in application.yml
test:
	./gradlew --console=colored :operator:clean :operator:test --rerun-tasks

test-pg19:
	./gradlew --console=colored :operator:clean :operator:test --rerun-tasks -Dquarkus.test.profile=test-pg19

test-pg18:
	./gradlew --console=colored :operator:clean :operator:test --rerun-tasks -Dquarkus.test.profile=test-pg18

test-pg17:
	./gradlew --console=colored :operator:clean :operator:test --rerun-tasks -Dquarkus.test.profile=test-pg17

test-pg16:
	./gradlew --console=colored :operator:clean :operator:test --rerun-tasks -Dquarkus.test.profile=test-pg16

test-pg15:
	./gradlew --console=colored :operator:clean :operator:test --rerun-tasks -Dquarkus.test.profile=test-pg15

### UTILITIES

lint:
	rumdl check .
	./gradlew --console=colored --continue spotlessCheck compileJava compileTestJava

lint-fix:
	./gradlew --console=colored spotlessApply
	rumdl check --fix .

# Flag targets as phony, to tell `make` that these are no file targets
.PHONY: init install run generate-jooq test test-pg19 test-pg18 test-pg17 test-pg16 test-pg15 lint lint-fix
