package experiment.readsplit.datasource;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import javax.sql.DataSource;
import experiment.readsplit.datasource.ReplicaRoutingDataSource.Node;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
public class DataSourceConfigurations {

  public static final String SINGLE_DB = "single-db";
  public static final String READ_SPLIT = "read-split";

  @Bean @Primary
  DataSource singleDbDataSource(DatabaseProperties p) {
    return hikari(p, p.source().jdbcUrl("single_db"), "single_db-source");
  }

  @Bean @Primary
  LocalContainerEntityManagerFactoryBean singleDbEntityManagerFactory(@Qualifier("singleDbDataSource") DataSource ds) {
    return emf(SINGLE_DB, ds);
  }

  @Bean @Primary
  PlatformTransactionManager singleDbTx(@Qualifier("singleDbEntityManagerFactory") LocalContainerEntityManagerFactoryBean emf) {
    return new JpaTransactionManager(emf.getObject());
  }

  @Bean
  DataSource readSplitDataSource(DatabaseProperties p) {
    // why: JpaTransactionManager 는 읽기 전용 속성을 등록하기 전에 커넥션을 획득한다. 프록시로 실제 획득을 첫 쿼리까지 미뤄야 레플리카를 선택한다
    return new LazyConnectionDataSourceProxy(routing(p, "read_split"));
  }

  @Bean
  LocalContainerEntityManagerFactoryBean readSplitEntityManagerFactory(@Qualifier("readSplitDataSource") DataSource ds) {
    return emf(READ_SPLIT, ds);
  }

  @Bean
  PlatformTransactionManager readSplitTx(@Qualifier("readSplitEntityManagerFactory") LocalContainerEntityManagerFactoryBean emf) {
    return new JpaTransactionManager(emf.getObject());
  }

  public static DataSource routing(DatabaseProperties p, String schema) {
    var routing = new ReplicaRoutingDataSource();
    var source = hikari(p, p.source().jdbcUrl(schema), schema + "-source");
    routing.setTargetDataSources(Map.of(Node.SOURCE, source, Node.REPLICA, hikari(p, p.replica().jdbcUrl(schema), schema + "-replica")));
    routing.setDefaultTargetDataSource(source);
    routing.afterPropertiesSet();
    return routing;
  }

  private static HikariDataSource hikari(DatabaseProperties p, String url, String poolName) {
    HikariDataSource ds = new HikariDataSource();
    ds.setJdbcUrl(url);
    ds.setUsername(p.username());
    ds.setPassword(p.password());
    ds.setPoolName(poolName);
    ds.setMaximumPoolSize(p.poolSize());
    return ds;
  }

  public static LocalContainerEntityManagerFactoryBean emf(String unit, DataSource ds) {
    var emf = new LocalContainerEntityManagerFactoryBean();
    emf.setPersistenceUnitName(unit);
    emf.setDataSource(ds);
    emf.setPackagesToScan("experiment.readsplit.order");
    emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
    emf.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none"));
    return emf;
  }
}
