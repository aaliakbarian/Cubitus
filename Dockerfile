FROM maven:3.9.16-eclipse-temurin-17-noble AS builder

WORKDIR /workspace
COPY pom.xml LICENSE.TXT README.md ./
COPY mondrian/pom.xml mondrian/build.xml mondrian/build-standalone.xml mondrian/README.txt mondrian/
COPY mondrian/src/main/ mondrian/src/main/
COPY server/pom.xml server/
COPY server/src/main/ server/src/main/
COPY server/src/test/java/ server/src/test/java/
COPY server/src/test/resources/ server/src/test/resources/

RUN mvn -pl server -am clean package
RUN mkdir -p /tmp/cubitus-root \
    && cd /tmp/cubitus-root \
    && jar -xf /workspace/server/target/cubitus-xmla-server-11.1.0.0-SNAPSHOT.war

FROM tomcat:10.1.59-jre17-temurin-noble

ARG CUBITUS_UID=10001
ARG CUBITUS_GID=10001

ENV CATALINA_TMPDIR=$CATALINA_HOME/temp

RUN rm -rf "$CATALINA_HOME/webapps" "$CATALINA_HOME/webapps.dist" \
    && mkdir -p "$CATALINA_HOME/webapps/ROOT" \
        "$CATALINA_HOME/work" "$CATALINA_HOME/temp" "$CATALINA_HOME/logs" \
        /opt/cubitus/config /opt/cubitus/licenses \
    && groupadd --gid "$CUBITUS_GID" cubitus \
    && useradd --uid "$CUBITUS_UID" --gid "$CUBITUS_GID" \
        --home-dir /nonexistent --no-create-home \
        --shell /usr/sbin/nologin cubitus

COPY --from=builder --chown=0:0 /tmp/cubitus-root/ "$CATALINA_HOME/webapps/ROOT/"
COPY --from=builder --chown=0:0 /workspace/LICENSE.TXT /opt/cubitus/licenses/LICENSE.TXT
COPY --from=builder --chown=0:0 /workspace/server/src/main/webapp/META-INF/licenses/CUP-10k-LICENSE.txt /opt/cubitus/licenses/CUP-10k-LICENSE.txt
COPY --from=builder --chown=0:0 /workspace/server/src/main/webapp/META-INF/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt /opt/cubitus/licenses/NIMBUS-JOSE-JWT-APACHE-2.0-LICENSE.txt

RUN chown -R root:root "$CATALINA_HOME/bin" "$CATALINA_HOME/lib" \
        "$CATALINA_HOME/conf" "$CATALINA_HOME/webapps" \
        /opt/cubitus/config /opt/cubitus/licenses /tmp /var/tmp /run/lock \
    && chmod -R go-w "$CATALINA_HOME/bin" "$CATALINA_HOME/lib" \
        "$CATALINA_HOME/conf" "$CATALINA_HOME/webapps" \
        /opt/cubitus/config /opt/cubitus/licenses \
    && find "$CATALINA_HOME/webapps" -type d -exec chmod 0555 {} + \
    && find "$CATALINA_HOME/webapps" -type f -exec chmod 0444 {} + \
    && chmod 0555 /opt/cubitus/config /opt/cubitus/licenses \
        /tmp /var/tmp /run/lock \
    && chown -R "$CUBITUS_UID:$CUBITUS_GID" \
        "$CATALINA_HOME/work" "$CATALINA_HOME/temp" "$CATALINA_HOME/logs" \
    && chmod 0750 "$CATALINA_HOME/work" "$CATALINA_HOME/temp" "$CATALINA_HOME/logs"

USER 10001:10001
EXPOSE 8080
CMD ["catalina.sh", "run"]
