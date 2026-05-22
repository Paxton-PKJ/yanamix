package me.paxton.yanamix.datasource.api

sealed interface DatasourceResult<out T> {
    data class Success<T>(val value: T) : DatasourceResult<T>

    data class Failure(val error: DatasourceError) : DatasourceResult<Nothing>
}
