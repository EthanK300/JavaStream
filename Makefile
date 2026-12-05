SRC_DIR     := src
OUT_DIR     := out
SERVER_SRC  := $(SRC_DIR)/server
CLIENT_SRC  := $(SRC_DIR)/client
COMMON_SRC  := $(SRC_DIR)/common
SERVER_OUT  := $(OUT_DIR)/server
CLIENT_OUT  := $(OUT_DIR)/client
SERVER_MAIN := server.ServerMain
CLIENT_MAIN := client.ClientMain

SERVER_SOURCES := $(shell find $(SERVER_SRC) -name '*.java' 2>/dev/null)
CLIENT_SOURCES := $(shell find $(CLIENT_SRC) -name '*.java' 2>/dev/null)
COMMON_SOURCES := $(shell find $(COMMON_SRC) $(SRC_DIR)/media -name '*.java' 2>/dev/null)

.PHONY: all server client clean run-server run-client

all: server client

server: $(SERVER_OUT)/.compiled

client: $(CLIENT_OUT)/.compiled

$(SERVER_OUT)/.compiled: $(SERVER_SOURCES) $(COMMON_SOURCES)
	rm -rf $(SERVER_OUT)
	mkdir -p $(SERVER_OUT)
	javac -d $(SERVER_OUT) $(SERVER_SOURCES) $(COMMON_SOURCES)
	@touch $@

$(CLIENT_OUT)/.compiled: $(CLIENT_SOURCES) $(COMMON_SOURCES)
	rm -rf $(CLIENT_OUT)
	mkdir -p $(CLIENT_OUT)
	javac -d $(CLIENT_OUT) $(CLIENT_SOURCES) $(COMMON_SOURCES)
	@touch $@

run-server: server
	java -cp $(SERVER_OUT) $(SERVER_MAIN) $(ARGS)

run-client: client
	java -cp $(CLIENT_OUT) $(CLIENT_MAIN) $(ARGS)

clean:
	rm -rf $(OUT_DIR)
