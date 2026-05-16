#!/usr/bin/env bash
mkdir -p out
javac -encoding UTF-8 -d out src/*.java
java -cp out FerrySimulation
