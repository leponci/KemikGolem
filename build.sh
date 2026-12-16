#!/bin/sh
# Gereken: JDK 21 + Maven.  Çıktı: target/KemikGolem-1.0.0.jar
mvn -q clean package && echo "Hazir: target/KemikGolem-1.0.0.jar -> sunucunun plugins klasorune at"
