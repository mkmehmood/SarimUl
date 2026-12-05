package com.example

import com.example.contract.CloudBackendContractSuite
import com.example.contract.ContractBackendHarness
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidCloudBackendContractTest : CloudBackendContractSuite() {
  override fun createHarness(): ContractBackendHarness = AndroidContractHarness()
}
