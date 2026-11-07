SRC_DIR := src
OUT_DIR := out
MAIN    := stream.ServerMain

SOURCES := $(shell find $(SRC_DIR) -name '*.java')

.PHONY: all clean run

all: $(OUT_DIR)/.compiled

$(OUT_DIR)/.compiled: $(SOURCES)
	mkdir -p $(OUT_DIR)
	javac -d $(OUT_DIR) $(SOURCES)
	@touch $@

run: all
	java -cp $(OUT_DIR) $(MAIN) $(ARGS)

clean:
	rm -rf $(OUT_DIR)
