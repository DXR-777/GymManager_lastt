package com.gympro.manager.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.gympro.manager.data.local.entities.PaymentEntity

@Dao
interface PaymentDao {

    @Insert
    suspend fun insert(payment: PaymentEntity): Long

    @Update
    suspend fun update(payment: PaymentEntity)

    @Query("DELETE FROM payments WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COALESCE(SUM(amount), 0) FROM payments WHERE subscriptionId = :subscriptionId")
    suspend fun totalForSubscription(subscriptionId: Long): Double

    /** دفعات الاشتراك من الأحدث إلى الأقدم (التصحيحات تُطبَّق على الأحدث أولاً). */
    @Query("SELECT * FROM payments WHERE subscriptionId = :subscriptionId ORDER BY paidAt DESC, id DESC")
    suspend fun forSubscription(subscriptionId: Long): List<PaymentEntity>

    @Query("SELECT p.* FROM payments p INNER JOIN subscriptions s ON s.id = p.subscriptionId " +
        "WHERE s.memberId = :memberId ORDER BY p.paidAt DESC, p.id DESC LIMIT 1")
    suspend fun latestForMember(memberId: Long): PaymentEntity?

    @Query("SELECT * FROM payments")
    suspend fun getAllRaw(): List<PaymentEntity>

    @Query("DELETE FROM payments")
    suspend fun deleteAllRaw()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(payments: List<PaymentEntity>)
}
