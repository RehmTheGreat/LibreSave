package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TxType

@Database(
    entities = [
        TransactionEntity::class,
        CategoryEntity::class,
        MerchantRuleEntity::class,
        RawAlertEntity::class,
        ChatMessageEntity::class,
        LocalModelEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class LibreSaveDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun categoryDao(): CategoryDao
    abstract fun merchantRuleDao(): MerchantRuleDao
    abstract fun rawAlertDao(): RawAlertDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun localModelDao(): LocalModelDao

    companion object {
        @Volatile
        private var INSTANCE: LibreSaveDatabase? = null

        fun getInstance(context: Context): LibreSaveDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LibreSaveDatabase::class.java,
                    "libresave.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        val defaultCategories: List<CategoryEntity> = listOf(
            CategoryEntity("food", "Food & Dining", "restaurant", 0xFFF59E0BL, TxType.EXPENSE, true),
            CategoryEntity("groceries", "Groceries", "shopping_cart", 0xFF22C55EL, TxType.EXPENSE, true),
            CategoryEntity("transport", "Transport", "directions_car", 0xFF38BDF8L, TxType.EXPENSE, true),
            CategoryEntity("bills", "Bills & Utilities", "receipt_long", 0xFFA78BFAL, TxType.EXPENSE, true),
            CategoryEntity("housing", "Rent & Housing", "home", 0xFF6366F1L, TxType.EXPENSE, true),
            CategoryEntity("shopping", "Shopping", "shopping_bag", 0xFFEC4899L, TxType.EXPENSE, true),
            CategoryEntity("health", "Health", "medical_services", 0xFF14B8A6L, TxType.EXPENSE, true),
            CategoryEntity("subscriptions", "Subscriptions", "subscriptions", 0xFFF97316L, TxType.EXPENSE, true),
            CategoryEntity("entertainment", "Entertainment", "movie", 0xFFE879F9L, TxType.EXPENSE, true),
            CategoryEntity("transfer", "Transfers", "swap_horiz", 0xFF94A3B8L, TxType.EXPENSE, true),
            CategoryEntity("other", "Uncategorized", "category", 0xFF64748BL, TxType.EXPENSE, true),
            CategoryEntity("salary", "Salary", "payments", 0xFF10B981L, TxType.INCOME, true),
            CategoryEntity("freelance", "Side Income", "work", 0xFF34D399L, TxType.INCOME, true),
            CategoryEntity("refund", "Refunds & Cashback", "replay", 0xFF2DD4BFL, TxType.INCOME, true)
        )

        val defaultLocalModels: List<LocalModelEntity> = listOf(
            LocalModelEntity(
                id = "lfm3_1_7b_heretic_q4_mp",
                displayName = "LFM3-1.7B Heretic (4-bit)",
                variantTag = "Uncensored / Heretic / Abliterated",
                quantization = "INT4 / Q4_K_M",
                runtimeType = LocalRuntimeType.MEDIAPIPE_TASK,
                modelIdentifier = "lfm3-1.7b-heretic-q4.task",
                downloadUrl = "",
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                recommendedFlags = "MediaPipe GPU (OpenCL/OpenGL ES) -> XNNPACK CPU fallback",
                notes = "Import or download a MediaPipe/LiteRT-converted 4-bit LFM3-1.7B Heretic/Abliterated .task bundle for direct zero-server on-device inference with GPU acceleration."
            ),
            LocalModelEntity(
                id = "k2_horizon_0_9b_abliterated_q4_mp",
                displayName = "K2 Horizon 0.9B Abliterated (4-bit)",
                variantTag = "Uncensored / Abliterated / Heretic",
                quantization = "INT4 / Q4_K_M",
                runtimeType = LocalRuntimeType.MEDIAPIPE_TASK,
                modelIdentifier = "k2-horizon-0.9b-abliterated-q4.task",
                downloadUrl = "",
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                recommendedFlags = "MediaPipe GPU (OpenCL) or XNNPACK 4-thread CPU (ultra-low thermal)",
                notes = "Ultra-fast sub-1B uncensored/abliterated model ideal for instant transaction categorization and low battery drain on Android."
            ),
            LocalModelEntity(
                id = "lfm3_1_7b_heretic_q4_gguf",
                displayName = "LFM3-1.7B Heretic Q4_K_M (llama.cpp)",
                variantTag = "Uncensored / Heretic GGUF",
                quantization = "Q4_K_M / Q4_0_4_8 (KleidiAI)",
                runtimeType = LocalRuntimeType.LOCALHOST_GGUF,
                modelIdentifier = "LFM3-1.7B-Heretic-Q4_K_M",
                downloadUrl = "",
                status = ModelDownloadStatus.READY,
                recommendedFlags = "llama-server -m LFM3-1.7B-Heretic-Q4_K_M.gguf --port 8080 -t 4 -fa on -ctk q8_0 -ctv q8_0 -c 4096 -ngl 99 --mlock",
                notes = "Fastest Android tok/s for raw GGUF via llama.cpp (ARMv8.2/KleidiAI Q4_0_4_8 or Vulkan GPU). Point Localhost URL to http://127.0.0.1:8080/v1."
            ),
            LocalModelEntity(
                id = "k2_horizon_0_9b_abliterated_q4_gguf",
                displayName = "K2 Horizon 0.9B Abliterated Q4_K_M (llama.cpp)",
                variantTag = "Uncensored / Abliterated GGUF",
                quantization = "Q4_K_M / Q4_0_4_8 (KleidiAI)",
                runtimeType = LocalRuntimeType.LOCALHOST_GGUF,
                modelIdentifier = "K2-Horizon-0.9B-Abliterated-Q4_K_M",
                downloadUrl = "",
                status = ModelDownloadStatus.READY,
                recommendedFlags = "llama-server -m K2-Horizon-0.9B-Abliterated-Q4_K_M.gguf --port 8080 -t 4 -fa on -ctk q8_0 -ctv q8_0 -c 4096 -ngl 99 --mlock",
                notes = "Blazing ~45-70 tok/s on ARM64 Snapdragon/Dimensity big cores with flash-attn + q8_0 KV cache quantization."
            )
        )
    }
}
