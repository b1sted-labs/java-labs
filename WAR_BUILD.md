# Сборка WAR-архивов

Документ описывает, как в проекте устроена сборка WAR-архивов (`lab6/build.gradle`, `lab7/build.gradle` и корневой `build.gradle`).

## Коротко

Проект — многомодульный Gradle build. Каждая лабораторная — отдельный модуль:

```text
java-labs/
├── settings.gradle          # include 'lab0' ... 'lab7'
├── build.gradle             # общая конфигурация и задачи war, warLab6, warLab7
├── lab0/ ... lab5/          # консольные приложения
├── lab6/                    # сервлет, WAR
└── lab7/                    # JSP-приложение, WAR
```

WAR собираются только в веб-модулях:

```bash
./gradlew war
   ├── :lab6:war → lab6/build/libs/lab6.war
   └── :lab7:war → lab7/build/libs/lab7.war
```

## Как это устроено по шагам

### 1. Корневой build

В корневом `build.gradle` для всех подпроектов задаются группа, версия, Java 21, репозиторий и кодировка:

```groovy
subprojects {
    group = 'ru.basted'
    version = '1.0-SNAPSHOT'

    apply plugin: 'java'

    repositories {
        mavenCentral()
    }

    java {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    tasks.withType(JavaCompile).configureEach {
        options.encoding = 'UTF-8'
    }
}
```

Здесь же определены агрегирующие задачи:

```groovy
tasks.register('war') {
    dependsOn ':lab6:war', ':lab7:war'
}

tasks.register('warLab6') {
    dependsOn ':lab6:war'
}

tasks.register('warLab7') {
    dependsOn ':lab7:war'
}
```

Поэтому работают оба варианта: `./gradlew war` и `./gradlew :lab6:war`.

### 2. Модуль lab6

`lab6/build.gradle`:

```groovy
plugins {
    id 'war'
}

dependencies {
    implementation 'jakarta.servlet.jsp.jstl:jakarta.servlet.jsp.jstl-api:3.0.0'
    implementation 'org.glassfish.web:jakarta.servlet.jsp.jstl:3.0.1'

    providedCompile 'jakarta.servlet:jakarta.servlet-api:6.0.0'
    providedCompile 'jakarta.servlet.jsp:jakarta.servlet.jsp-api:3.1.0'
    providedCompile 'jakarta.el:jakarta.el-api:5.0.0'
}

war {
    archiveFileName = 'lab6.war'
}
```

- `implementation` — JSTL API и реализация; они попадают в `WEB-INF/lib`.
- `providedCompile` — Servlet/JSP/EL API; они нужны только для компиляции, в архив не попадают, потому что предоставляются Tomcat.
- `archiveFileName` — фиксированное имя без версии, чтобы URL был `/lab6/...`.

### 3. Модуль lab7

`lab7/build.gradle` устроен так же, но дополнительно подключает драйвер MySQL:

```groovy
dependencies {
    implementation 'jakarta.servlet.jsp.jstl:jakarta.servlet.jsp.jstl-api:3.0.0'
    implementation 'org.glassfish.web:jakarta.servlet.jsp.jstl:3.0.1'
    implementation files('../lib/mysql-connector-j-26.7.0.jar')

    providedCompile 'jakarta.servlet:jakarta.servlet-api:6.0.0'
    providedCompile 'jakarta.servlet.jsp:jakarta.servlet.jsp-api:3.1.0'
    providedCompile 'jakarta.el:jakarta.el-api:5.0.0'
}

war {
    archiveFileName = 'lab7.war'
}
```

Драйвер MySQL нужен во время выполнения, поэтому он лежит в `implementation`, а не в `providedCompile`, и оказывается в `WEB-INF/lib`.

### 4. Стандартная раскладка модуля

Плагин `war` сам забирает:

- классы из `labN/src/main/java` → `WEB-INF/classes`;
- ресурсы из `labN/src/main/resources` → `WEB-INF/classes`;
- содержимое `labN/src/main/webapp` → корень WAR.

Поэтому отдельные задачи `Sync` и ручное перечисление файлов больше не нужны: у каждого веб-модуля свой `webapp`.

Структура lab6:

```text
lab6/
├── build.gradle
└── src/main/
    ├── java/ru/basted/javalabs/lab6/ArrayServlet.java
    └── webapp/
        ├── WEB-INF/array.jsp
        └── css/array-styles.css
```

Структура lab7:

```text
lab7/
├── build.gradle
└── src/main/
    ├── java/ru/basted/javalabs/lab7/
    │   ├── controller/AppContextListener.java
    │   ├── dao/
    │   ├── db/
    │   ├── model/
    │   ├── servlet/WinningTicketServlet.java
    │   └── util/
    └── webapp/
        ├── META-INF/context.xml
        ├── WEB-INF/web.xml
        ├── WEB-INF/lottery.jsp
        └── css/lottery-styles.css
```

## Что лежит внутри

**lab6.war** (15 записей):

```text
WEB-INF/lib/jakarta.servlet.jsp.jstl-api-3.0.0.jar
WEB-INF/lib/jakarta.servlet.jsp.jstl-3.0.1.jar
WEB-INF/array.jsp
css/array-styles.css
WEB-INF/classes/ru/basted/javalabs/lab6/ArrayServlet.class
```

`web.xml` нет — сервлет регистрируется аннотацией `@WebServlet`.

**lab7.war** (34 записи): те же JSTL, плюс `mysql-connector-j-26.7.0.jar`, `META-INF/context.xml`, `WEB-INF/web.xml`, `WEB-INF/lottery.jsp`, классы `lab7` и CSS.

## Полезные команды

```bash
./gradlew :lab6:war      # только lab6.war
./gradlew :lab7:war      # только lab7.war
./gradlew war            # оба
./gradlew warLab6        # псевдоним для :lab6:war
./gradlew warLab7        # псевдоним для :lab7:war
./gradlew clean build    # полная пересборка
```

## Нюансы

- API сервлетов намеренно не пакуется — иначе конфликт с классами Tomcat 10.
- JSTL и драйвер MySQL, наоборот, должны быть внутри WAR: Tomcat не предоставляет их приложению.
- `META-INF/context.xml` из `lab7/src/main/webapp` описывает JNDI-ресурс `jdbc/MyDB`; Tomcat создаёт по нему пул соединений.
- Даты файлов в архиве — `1980-02-01`: Gradle по умолчанию делает архивы воспроизводимыми, чтобы одинаковый код давал побайтно одинаковый WAR.
