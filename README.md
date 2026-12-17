# Moera Node

## Resources

* Live network: https://web.moera.org
* Read more about Moera at https://moera.org
* Learn more about Moera nodes: http://moera.org/overview/node.html
* Bugs and feature requests: https://github.com/MoeraOrg/moera-issues/issues
* How to set up a complete Moera Development Environment:
http://moera.org/development/development-environment.html

## Installation instructions

1. As prerequisites, you need to have Java 21+, PostgreSQL 12+, and
   ffmpeg 6.1+ installed. In all major Linux distributions, you can install
   them from the main package repository.
2. Create a PostgreSQL user `<username>` with password `<password>` and
   an empty database `<dbname>` owned by this user
   (see [detailed instructions][2]).
3. Create a directory `<media>`, where the server will keep media files.
4. Go to the source directory.
5. Create `application-dev.yml` file with the following content
   (see [details about configuration][3]):
   
   ```yaml
   spring:
     datasource:
       url: jdbc:postgresql:<dbname>?characterEncoding=UTF-8
       username: <username>
       password: <password>
     flyway:
       user: <username>
       password: <password>
   node:
     root-secret: <secret>
     media:
       path: <media>
   ```

   `<secret>` must be a long random string of letters and digits
     without spaces.

6. By default, the server runs on port 8081. If you want it to run on a
   different port, add these lines to the file above:
    
   ```yaml
   server:
     port: <port number>
   ```
7. Execute `./run` script.
8. If you use your own [naming server][1], make sure its location is set
   correctly in node settings.

## Running tests

Run Maven from the project root. A full check requires both the unit tests
and the integration tests.

### Unit tests

For everyday development, run `mvn -Pfast-tests test`. This profile runs up
to four test classes in parallel, keeps methods within each class sequential
and limits JIT compilation in the test JVM. Unit tests require no database.

To speed up Maven startup as well, limit JIT compilation for Maven itself.

```sh
MAVEN_OPTS="${MAVEN_OPTS:-} -XX:TieredStopAtLevel=1" mvn -Pfast-tests test
```

Use `mvn test` for a sequential run with the default JVM settings. To run
a single class, use `mvn -Pfast-tests -Dtest=ImageScalerTest test`.

The fast profile loads the Byte Buddy agent for Mockito automatically.
On JDK 25, set `MOERA_BYTE_BUDDY_AGENT` to the full path of
`byte-buddy-agent-<version>.jar` in your local Maven repository and add
`-DargLine="-javaagent:$MOERA_BYTE_BUDDY_AGENT"` to Maven commands **without**
`-Pfast-tests`, including the integration test command below.

### Integration tests

Use a **fresh, disposable PostgreSQL database** for each full run. The tests
apply migrations and write data. The PostgreSQL role must be able to create
databases and install the `uuid-ossp` extension. By default, the tests
connect as your operating system user.

```sh
createdb -h localhost moera_node_test &&
  mvn -Dtest='*IT' -Dsurefire.runOrder=alphabetical \
    -Dmoera.test.database=jdbc:postgresql://localhost/moera_node_test test
```

Alphabetical order runs `TokenHashingIT` first, while the database is still
empty. Without `moera.test.database`, JUnit skips the integration tests.
Discard the test database after the run.

[1]: https://github.com/MoeraOrg/moera-naming
[2]: https://moera.org/administration/installation/create-db.html
[3]: https://moera.org/administration/installation/config.html
