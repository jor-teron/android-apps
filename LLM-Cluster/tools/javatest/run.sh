#!/bin/bash
set -e
J=/home/box/jdks/jdk-17.0.20.1+1
S=/workspace/llm-cluster/app/src/main/java/com/jor/llmcluster
cd /workspace/llm-cluster/tools/javatest
rm -rf out && mkdir out
$J/bin/javac -nowarn -cp /workspace/agent-tools/json-20240303.jar -d out $(find stubs -name '*.java') \
  $S/LlamaEngine.java $S/Prefs.java $S/MiniHttp.java $S/ThinkSplitter.java $S/ModelCatalog.java $S/ChatStore.java $S/WorkerNode.java $S/Coordinator.java $S/ApiServer.java HostTest.java
$J/bin/java -Djava.library.path=build-pic -cp out:/workspace/agent-tools/json-20240303.jar HostTest
