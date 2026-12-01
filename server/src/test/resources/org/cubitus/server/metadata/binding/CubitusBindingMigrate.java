import java.sql.*;
import org.postgresql.ds.PGSimpleDataSource;
import org.cubitus.server.metadata.jdbc.*;

class CubitusBindingMigrate {
    public static void main(String[] args) throws Exception {
        var ds = new PGSimpleDataSource(); ds.setURL(args[1]); ds.setUser("postgres");
        var source = new MetadataMigrationSource();
        if (args[0].equals("v9")) {
            var resources = source.load().subList(0, 9).stream().map(MetadataMigration::resourceName).toList();
            source = new MetadataMigrationSource(MetadataMigrationSource.class.getClassLoader(), resources);
        }
        try {
            new MetadataMigrationRunner(source).migrate(ds);
            if (args[0].equals("expectfail")) throw new AssertionError("V011 unexpectedly accepted unsafe legacy literal");
        } catch (IllegalStateException failure) {
            if (!args[0].equals("expectfail")) throw failure;
            Throwable cause = failure;
            while (cause != null && !(cause instanceof SQLException)) cause = cause.getCause();
            if (!(cause instanceof SQLException sql) || !"23514".equals(sql.getSQLState())
                || sql.getMessage() == null || !sql.getMessage().contains(
                    "Cannot safely bind legacy static security members; repair the affected definition before upgrade")) throw failure;
            try (var c = ds.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                "SELECT (SELECT max(version) FROM cubitus_schema_history) = 10, "
                + "NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='cubitus_security_permission' AND column_name='source_dimension_name'), "
                + "EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid='cubitus_security_permission'::regclass AND tgname='cubitus_security_permission_identity' AND tgenabled='O'), "
                + "EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='cubitus_dimension_usage' AND column_name='assl_id')")) {
                if (!r.next() || !r.getBoolean(1) || !r.getBoolean(2) || !r.getBoolean(3) || !r.getBoolean(4))
                    throw new AssertionError("V011 rollback, trigger restoration, or V010 commit failed");
            }
            System.out.println("PASS V011 rejects unsafe input with SQLSTATE 23514; V010 remains committed and V011 rolls back");
        }
    }
}
