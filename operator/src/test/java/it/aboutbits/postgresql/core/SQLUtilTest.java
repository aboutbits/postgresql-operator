package it.aboutbits.postgresql.core;

import org.jooq.Field;
import org.jooq.QueryPart;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.sql;
import static org.jooq.impl.DSL.unquotedName;
import static org.jooq.impl.DSL.using;

@NullMarked
class SQLUtilTest {
    @Nested
    class ConcatenateQueryPartsWithSpaces {
        @Test
        @DisplayName("when empty, should return empty string")
        void whenEmpty_shouldReturnEmptyString() {
            // given / when
            var result = SQLUtil.concatenateQueryPartsWithSpaces(List.of());

            // then
            assertThat(render(result)).isEmpty();
        }

        @Test
        @DisplayName("when single item, should return item")
        void whenSingleItem_shouldReturnItem() {
            // given
            var part = sql("item1");

            // when
            var result = SQLUtil.concatenateQueryPartsWithSpaces(List.of(part));

            // then
            assertThat(render(result)).isEqualTo("item1");
        }

        @Test
        @DisplayName("when multiple items, should join with spaces")
        void whenMultipleItems_shouldJoinWithSpaces() {
            // given
            var parts = List.of(sql("item1"), sql("item2"), sql("item3"));

            // when
            var result = SQLUtil.concatenateQueryPartsWithSpaces(parts);

            // then
            assertThat(render(result)).isEqualTo("item1 item2 item3");
        }
    }

    @Nested
    class ConcatenateQueryPartsWithComma {
        @Test
        @DisplayName("when empty, should return empty string")
        void whenEmpty_shouldReturnEmptyString() {
            // given / when
            var result = SQLUtil.concatenateQueryPartsWithComma(List.of());

            // then
            assertThat(render(result)).isEmpty();
        }

        @Test
        @DisplayName("when single item, should return item")
        void whenSingleItem_shouldReturnItem() {
            // given
            var part = sql("item1");

            // when
            var result = SQLUtil.concatenateQueryPartsWithComma(List.of(part));

            // then
            assertThat(render(result)).isEqualTo("item1");
        }

        @Test
        @DisplayName("when multiple items, should join with comma")
        void whenMultipleItems_shouldJoinWithComma() {
            // given
            var parts = List.of(sql("item1"), sql("item2"), sql("item3"));

            // when
            var result = SQLUtil.concatenateQueryPartsWithComma(parts);

            // then
            assertThat(render(result)).isEqualTo("item1, item2, item3");
        }
    }

    @Nested
    class RoleOid {
        @Test
        @DisplayName("should look up the role by its exact name")
        void shouldLookUpTheRoleByItsExactName() {
            // given / when
            var result = SQLUtil.roleOid("App");

            // then
            assertThat(render(result)).isEqualTo("pg_catalog.quote_ident(?)::regrole");
            assertThat(bindValues(result)).containsExactly("App");
        }

        @Test
        @DisplayName("should give the OID 0 of PUBLIC for the role public")
        void shouldGiveTheOidOfPublicForThePublicRole() {
            // given / when
            var result = SQLUtil.roleOid("public");

            // then
            assertThat(render(result)).isEqualTo("0");
            assertThat(bindValues(result)).isEmpty();
        }
    }

    @Nested
    class RoleName {
        @Test
        @DisplayName("should quote the name of a named role")
        void shouldQuoteTheNameOfANamedRole() {
            // given / when
            var result = SQLUtil.roleName("App");

            // then
            assertThat(render(result)).isEqualTo("\"App\"");
        }

        @Test
        @DisplayName("should give the keyword public for the role public")
        void shouldGiveTheKeywordForThePublicRole() {
            // given / when
            var result = SQLUtil.roleName("public");

            // then
            assertThat(render(result)).isEqualTo("public");
        }
    }

    @Nested
    class AclOfGrantee {
        private final Field<String[]> acl = field(unquotedName("acl"), String[].class);
        private final Field<Long> owner = field(unquotedName("owner"), Long.class);

        @Test
        @DisplayName("should keep the ACL of a named role")
        void shouldKeepTheAclOfANamedRole() {
            // given / when
            var result = SQLUtil.aclOfGrantee(acl, "f", owner, "App");

            // then
            assertThat(result).isSameAs(acl);
        }

        @Test
        @DisplayName("should fall back to the built-in default ACL for the role public")
        void shouldFallBackToTheDefaultAclForThePublicRole() {
            // given / when
            var result = SQLUtil.aclOfGrantee(acl, "f", owner, "public");

            // then
            assertThat(render(result)).isEqualTo("coalesce(acl, pg_catalog.acldefault('f'::\"char\", owner::oid))");
            assertThat(bindValues(result)).isEmpty();
        }
    }

    @Nested
    class NamespaceOid {
        @Test
        @DisplayName("should look up the schema by its exact name")
        void shouldLookUpTheSchemaByItsExactName() {
            // given / when
            var result = SQLUtil.namespaceOid("App");

            // then
            assertThat(render(result)).isEqualTo("pg_catalog.quote_ident(?)::regnamespace");
            assertThat(bindValues(result)).containsExactly("App");
        }
    }

    @Nested
    class RoleExists {
        @Test
        @DisplayName("should check the role by its exact name without failing for a missing role")
        void shouldCheckTheRoleByItsExactName() {
            // given / when
            var result = SQLUtil.roleExists("App");

            // then
            assertThat(render(result)).isEqualTo("(pg_catalog.to_regrole(pg_catalog.quote_ident(?)) is not null)");
            assertThat(bindValues(result)).containsExactly("App");
        }
    }

    @Nested
    class NamespaceExists {
        @Test
        @DisplayName("should check the schema by its exact name without failing for a missing schema")
        void shouldCheckTheSchemaByItsExactName() {
            // given / when
            var result = SQLUtil.namespaceExists("App");

            // then
            assertThat(render(result)).isEqualTo("(pg_catalog.to_regnamespace(pg_catalog.quote_ident(?)) is not null)");
            assertThat(bindValues(result)).containsExactly("App");
        }
    }

    private static String render(QueryPart queryPart) {
        return using(SQLDialect.POSTGRES).render(queryPart);
    }

    private static List<Object> bindValues(QueryPart queryPart) {
        return using(SQLDialect.POSTGRES).extractBindValues(queryPart);
    }

    @Nested
    class HasSqlState {
        @Test
        @DisplayName("when the exception is an SQLException with the SQLSTATE, should return true")
        void whenTopLevelMatch_shouldReturnTrue() {
            // given
            var exception = new SQLException("missing", "3D000");

            // when / then
            assertThat(SQLUtil.hasSqlState(exception, "3D000")).isTrue();
        }

        @Test
        @DisplayName("when a cause is an SQLException with the SQLSTATE, should return true")
        void whenCauseMatch_shouldReturnTrue() {
            // given
            var exception = new DataAccessException("wrapped", new SQLException("missing", "3D000"));

            // when / then
            assertThat(SQLUtil.hasSqlState(exception, "3D000")).isTrue();
        }

        @Test
        @DisplayName("when the SQLException has another SQLSTATE, should return false")
        void whenOtherSqlState_shouldReturnFalse() {
            // given
            var exception = new DataAccessException("wrapped", new SQLException("denied", "42501"));

            // when / then
            assertThat(SQLUtil.hasSqlState(exception, "3D000")).isFalse();
        }

        @Test
        @DisplayName("when the SQLException has no SQLSTATE, should return false")
        void whenNullSqlState_shouldReturnFalse() {
            // given
            var exception = new SQLException("no state");

            // when / then
            assertThat(SQLUtil.hasSqlState(exception, "3D000")).isFalse();
        }

        @Test
        @DisplayName("when no SQLException is in the chain, should return false")
        void whenNoSqlException_shouldReturnFalse() {
            // given
            var exception = new IllegalStateException("plain", new RuntimeException("cause"));

            // when / then
            assertThat(SQLUtil.hasSqlState(exception, "3D000")).isFalse();
        }
    }
}
