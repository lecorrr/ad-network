# Everything a person starts by hand. "make" alone lists it.

MVN := ./mvnw --batch-mode --no-transfer-progress
# The settings of the machine for Java would change what is measured.
JAVA := env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
VERSION := 0.1.3

.DEFAULT_GOAL := help
.PHONY: help native check sanitizers mutation stress bench bench-http up visitors break storm bench-writer train down

help: ## this list
	@sed -n 's/^\([a-z-]*\):.*## \(.*\)/  \1\t\2/p' $(MAKEFILE_LIST) | expand -t 15

native: ## builds the C++ part and runs its tests
	cd native && cmake --preset release && cmake --build --preset release && ctest --preset release

check: native ## what the pipeline runs: all tests in C++ and Java, against real databases (needs Docker)
	$(MVN) verify -Dadscore.required=true

sanitizers: ## the C++ tests again, once for memory errors and once for data races
	cd native && for preset in asan tsan; do \
		cmake --preset $$preset && cmake --build --preset $$preset && ctest --preset $$preset || exit 1; \
	done

mutation: native ## changes the code in small ways and looks whether a test notices
	$(MVN) -P mutation test-compile pitest:mutationCoverage -Dadscore.required=true \
		-pl contracts,ad-engine,ad-server,event-writer,campaign-service -am

stress: ## lets threads meet in everything they share, a few hundred million times
	$(MVN) package -Dmaven.test.skip=true -pl concurrency-tests -am
	mkdir -p bench-results/stress
	cd bench-results/stress && $(JAVA) -jar ../../concurrency-tests/target/concurrency-tests-$(VERSION).jar -m quick

bench: native ## the micro benchmarks; "make bench ONLY=Auction" runs some of them
	$(MVN) package -Dmaven.test.skip=true -pl benchmarks -am
	$(JAVA) -jar benchmarks/target/benchmarks-$(VERSION).jar $(ONLY)

bench-http: native ## this project's HTTP server against Netty, ActiveJ and the JDK's
	$(MVN) package -Dmaven.test.skip=true -pl benchmarks -am
	scripts/bench-http.sh

up: ## builds the images and starts everything on this machine
	scripts/secrets.sh
	docker compose up --detach --build --wait

visitors: ## a minute of visitors, and whether the reports say what they saw
	docker compose run --rm visitor-sim

break: ## kills one program after the other while visitors come, and compares again
	scripts/break-things.sh

storm: ## 10,000 campaigns, and thousands of pages a second that ask for an ad
	scripts/storm.sh

bench-writer: ## how many events a second get from Kafka into ClickHouse
	scripts/bench-writer.sh

train: ## trains the click model with what visitors have done
	scripts/train.sh

down: ## stops everything and keeps the data
	docker compose --profile by-hand down
