## Welcome to Mondrian
Mondrian is an Online Analytical Processing (OLAP) server that enables business users to analyze large quantities of data in real-time.  Mondrian implements the Olap4J API.

## Building the engine

Requirements:

- JDK 17
- Maven 3.8 or newer

From the repository root, build the core Mondrian engine with:

```bash
mvn clean package
```

This is the only supported build command for this milestone. Integration-test
migration, Docker/FoodMart setup, and CmdRunner execution are deferred to later
milestones.
