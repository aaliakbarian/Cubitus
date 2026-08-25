# Welcome to Mondrian
Mondrian is an Online Analytical Processing (OLAP) server that enables business users to analyze large quantities of data in real-time.

## Sub modules
  * **mondrian** - the core mondrian java library
  * **workbench** - A desktop GUI for generating Mondrian schemas

## Building the engine

Requirements:

- JDK 17
- Maven 3.8 or newer

Build the core Mondrian engine from the repository root:

```bash
mvn clean package
```

The reactor builds only the `mondrian` module. Workbench, assemblies,
integration tests, Docker/FoodMart setup, and CmdRunner execution are
deferred to later milestones.
