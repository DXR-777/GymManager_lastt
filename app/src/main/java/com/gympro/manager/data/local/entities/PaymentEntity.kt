package com.gympro.manager.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.gympro.manager.model.PaymentMethod

/**
 * دفعة فعلية استُلمت على اشتراك — سجلّ دفتري (Ledger) لكل مبلغ دخل الصندوق وتاريخ دخوله.
 *
 * لماذا وُجد: كان الاشتراك يحمل تاريخ تحصيل واحداً فقط (SubscriptionEntity.paidAt) ومبلغاً واحداً،
 * فعند دفع جزئي (40 من 100 في يناير) ثم تسديد الباقي (60 في فبراير) كان الاشتراك كله يُنسَب
 * إلى فبراير: يناير يفقد الـ40 التي استلمها فعلاً بأثر رجعي، وفبراير يُظهر 100 وهو لم يستلم
 * فيه إلا 60. الآن كل دفعة صف مستقل بتاريخها، وتقارير الإيراد تجمع هذا الجدول فقط.
 *
 * القاعدة الثابتة (يحافظ عليها GymRepository وحده): مجموع دفعات الاشتراك = السعر الكامل إن كان
 * isPaid، وإلا = paidAmount (أو 0). حقلا isPaid/paidAmount في الاشتراك يبقيان مصدر "الحالة"
 * (مدفوع/جزئي/غير مدفوع)، وهذا الجدول مصدر "متى دخل كل مبلغ".
 *
 * onDelete = CASCADE: حذف اشتراك نفسه يحذف دفعاته (كما كان إيراده يختفي معه سابقاً). أما حذف العضو
 * فيفصل اشتراكاته فقط (SET_NULL على الاشتراك) فتبقى دفعاته محسوبة في الإيراد التاريخي.
 */
@Entity(
    tableName = "payments",
    foreignKeys = [ForeignKey(
        entity = SubscriptionEntity::class,
        parentColumns = ["id"],
        childColumns = ["subscriptionId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("subscriptionId"), Index("paidAt")]
)
data class PaymentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val subscriptionId: Long,
    /** المبلغ الذي استُلم في هذه الدفعة (موجب دائماً). */
    val amount: Double,
    /** لحظة الاستلام الفعلية — أساس نسبة المبلغ إلى اليوم/الشهر في تقارير الإيراد. */
    val paidAt: Long,
    val paymentMethod: PaymentMethod = PaymentMethod.PALPAY
)
