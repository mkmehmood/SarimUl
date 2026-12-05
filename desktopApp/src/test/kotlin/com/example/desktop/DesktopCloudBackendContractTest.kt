package com.example.desktop

import com.example.contract.CloudBackendContractSuite
import com.example.contract.ContractBackendHarness

class DesktopCloudBackendContractTest : CloudBackendContractSuite() {
  override fun createHarness(): ContractBackendHarness = DesktopContractHarness()
}
