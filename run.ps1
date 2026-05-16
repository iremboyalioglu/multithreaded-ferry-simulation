mkdir out -ErrorAction SilentlyContinue
javac -encoding UTF-8 -d out src\*.java
java -cp out FerrySimulation
