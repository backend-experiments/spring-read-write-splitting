package experiment.readsplit

import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import javax.sql.DataSource
import experiment.readsplit.datasource.DatabaseProperties
import experiment.readsplit.datasource.DataSourceConfigurations
import experiment.readsplit.order.OrderOperations
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional

/**
 * 라우팅 데이터소스를 지연 커넥션 프록시 없이 JPA 에 연결한 구성.
 * 프록시의 역할을 확인하기 위해 테스트에서만 사용한다.
 */
@TestConfiguration
class WithoutLazyProxyConfiguration {

  @Bean
  DataSource withoutLazyDataSource(DatabaseProperties p) {
    DataSourceConfigurations.routing(p, "read_split")
  }

  @Bean
  LocalContainerEntityManagerFactoryBean withoutLazyEntityManagerFactory(@Qualifier("withoutLazyDataSource") DataSource ds) {
    DataSourceConfigurations.emf("withoutLazy", ds)
  }

  @Bean
  PlatformTransactionManager withoutLazyTx(@Qualifier("withoutLazyEntityManagerFactory") LocalContainerEntityManagerFactoryBean emf) {
    new JpaTransactionManager(emf.object)
  }

  @Bean
  WithoutLazyProxyOrderOperations withoutLazyProxyOrderOperations() {
    new WithoutLazyProxyOrderOperations()
  }

  static class WithoutLazyProxyOrderOperations extends OrderOperations {
    @PersistenceContext(unitName = "withoutLazy")
    private EntityManager em

    @Override
    protected EntityManager em() { em }

    @Override
    @Transactional(transactionManager = "withoutLazyTx", readOnly = true)
    ReadResult aggregateRecent(int rows) { doAggregate(rows) }

    @Override
    @Transactional(transactionManager = "withoutLazyTx")
    WriteResult place() { doPlace() }

    @Override
    @Transactional(transactionManager = "withoutLazyTx", readOnly = true)
    int readOnlyServerId() { serverId() }
  }
}
