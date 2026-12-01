package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.data.repository.SarimRepository
import kotlin.reflect.KClass

class BaseLedgerViewModelFactory(private val repository: SarimRepository) : ViewModelProvider.Factory {
  fun createLedgerViewModel(): BaseLedgerViewModel = BaseLedgerViewModel(repository)

  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T =
    BaseLedgerViewModel(repository) as T
}
