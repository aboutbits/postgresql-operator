package it.aboutbits.postgresql.crd.role;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.jooq.impl.DSL.using;

import java.sql.SQLException;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.tools.jdbc.MockConnection;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class RoleServiceTest {
    private static final String ERROR_NOT_SHOWN =
            "Statement failed, the server error contains the password and is not shown [sql=%s, sqlState=22023]";

    private final RoleService roleService = new RoleService();

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', textBlock = """
                    hunter2,  ERROR: password hunter2 is too weak
                    hunter'2, ERROR: password 'hunter''2' is too weak
                    hunter\\2, ERROR: password E'hunter\\\\2' is too weak
                    app,      ERROR: permission denied to alter role app
                    """)
    @DisplayName("When the error of the server contains the password, the error and the cause should be left out")
    void whenServerErrorContainsPassword_leavesOutErrorAndCause(String password, String serverError) {
        var tx = failingContext(serverError);
        var spec = roleSpec();

        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> roleService.createRole(tx, spec, password))
                .withMessage(ERROR_NOT_SHOWN.formatted("create role \"app\" with LOGIN PASSWORD '***' INHERIT"))
                .withNoCause();
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> roleService.alterRole(tx, spec, spec.getFlags(), true, true, password))
                .withMessage(ERROR_NOT_SHOWN.formatted("alter role \"app\" with PASSWORD '***'"))
                .withNoCause();
    }

    @Test
    @DisplayName("When the error of the server does not contain the password, it should stay the cause")
    void createRole_whenServerErrorHasNoPassword_keepsCause() {
        var tx = failingContext("ERROR: permission denied to create role");

        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> roleService.createRole(tx, roleSpec(), "hunter2"))
                .withMessage(
                        "Statement failed [sql=create role \"app\" with LOGIN PASSWORD '***' INHERIT, error=ERROR: permission denied to create role]")
                .havingCause()
                .isInstanceOf(SQLException.class);
    }

    private static DSLContext failingContext(String message) {
        return using(
                new MockConnection(_ -> {
                    throw new SQLException(message, "22023");
                }),
                SQLDialect.POSTGRES);
    }

    private static RoleSpec roleSpec() {
        var spec = new RoleSpec();
        spec.setName("app");
        return spec;
    }
}
