FROM dlz4/jre17
WORKDIR /app
COPY dlz-lens-admin/target/dlz-lens-admin-*.jar /app/admin.jar
USER root
RUN mkdir -p /app/data && chown 10001:10001 /app/data
USER 10001:10001
VOLUME ["/app/data"]
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "/app/admin.jar"]
