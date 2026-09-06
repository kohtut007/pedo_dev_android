package com.devzyden.pedodevandroid.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.devzyden.pedodevandroid.data.local.entity.DailyStepEntity
import kotlinx.coroutines.flow.Flow

@Dao
abstract class DailyStepDao {

    @Insert(
        onConflict = OnConflictStrategy.IGNORE,
    )
    protected abstract suspend fun insertIfAbsent(
        entity: DailyStepEntity,
    ): Long

    @Query(
        """
        UPDATE daily_steps
        SET step_count = step_count + :delta,
            last_updated_at = :updatedAt
        WHERE date = :date
        """
    )
    protected abstract suspend fun incrementInternal(
        date: String,
        delta: Int,
        updatedAt: Long,
    )

    @Query(
        """
        SELECT COALESCE(
            (
                SELECT step_count
                FROM daily_steps
                WHERE date = :date
                LIMIT 1
            ),
            0
        )
        """
    )
    abstract suspend fun getStepCount(
        date: String,
    ): Int

    @Query(
        """
        SELECT *
        FROM daily_steps
        WHERE date = :date
        LIMIT 1
        """
    )
    abstract fun observeDay(
        date: String,
    ): Flow<DailyStepEntity?>

    @Query(
        """
        SELECT *
        FROM daily_steps
        WHERE date BETWEEN :startDate AND :endDate
        ORDER BY date ASC
        """
    )
    abstract fun observeRange(
        startDate: String,
        endDate: String,
    ): Flow<List<DailyStepEntity>>

    @Query(
        """
        SELECT COALESCE(
            SUM(step_count),
            0
        )
        FROM daily_steps
        WHERE date BETWEEN :startDate AND :endDate
        """
    )
    abstract fun observeTotalForRange(
        startDate: String,
        endDate: String,
    ): Flow<Int>

    @Query(
        """
        SELECT COALESCE(
            SUM(step_count),
            0
        )
        FROM daily_steps
        WHERE date BETWEEN :startDate AND :endDate
        """
    )
    abstract suspend fun getTotalForRange(
        startDate: String,
        endDate: String,
    ): Int

    @Transaction
    open suspend fun addSteps(
        date: String,
        delta: Int,
        updatedAt: Long,
    ): Int {

        if (delta <= 0) {
            return getStepCount(
                date,
            )
        }

        insertIfAbsent(
            DailyStepEntity(
                date = date,
                stepCount = 0,
                lastUpdatedAt = updatedAt,
            ),
        )

        incrementInternal(
            date = date,
            delta = delta,
            updatedAt = updatedAt,
        )

        return getStepCount(
            date,
        )
    }
}