#include <jni.h>
#include <vulkan/vulkan.h>
#include "vulkan_compute_spv.h"
#include <cmath>
#include <sstream>
#include <string>
#include <vector>

static std::string fail(const char* stage, VkResult result) {
    std::ostringstream out;
    out << "{\"passed\":false,\"stage\":\"" << stage << "\",\"vkResult\":" << result << "}";
    return out.str();
}

extern "C" JNIEXPORT jstring JNICALL
Java_studio_zypher_rendernode_VulkanNative_computeTest(JNIEnv* env, jobject) {
    VkInstance instance = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkShaderModule shader = VK_NULL_HANDLE;
    VkDescriptorSetLayout descriptorLayout = VK_NULL_HANDLE;
    VkPipelineLayout pipelineLayout = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkDescriptorPool descriptorPool = VK_NULL_HANDLE;
    VkCommandPool commandPool = VK_NULL_HANDLE;
    VkResult result = VK_SUCCESS;
    std::string response;

    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "Zypher Vulkan Compute Proof";
    app.apiVersion = VK_API_VERSION_1_0;
    VkInstanceCreateInfo instanceInfo{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    instanceInfo.pApplicationInfo = &app;
    result = vkCreateInstance(&instanceInfo, nullptr, &instance);
    if (result != VK_SUCCESS) return env->NewStringUTF(fail("vkCreateInstance", result).c_str());

    uint32_t physicalCount = 0;
    result = vkEnumeratePhysicalDevices(instance, &physicalCount, nullptr);
    if (result != VK_SUCCESS || physicalCount == 0) {
        vkDestroyInstance(instance, nullptr);
        return env->NewStringUTF(fail("vkEnumeratePhysicalDevices", result).c_str());
    }
    std::vector<VkPhysicalDevice> physicals(physicalCount);
    vkEnumeratePhysicalDevices(instance, &physicalCount, physicals.data());

    VkPhysicalDevice physical = VK_NULL_HANDLE;
    uint32_t queueFamily = 0;
    VkPhysicalDeviceProperties properties{};
    for (auto candidate : physicals) {
        uint32_t count = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, nullptr);
        std::vector<VkQueueFamilyProperties> families(count);
        vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, families.data());
        for (uint32_t i = 0; i < count; ++i) {
            if (families[i].queueCount > 0 && (families[i].queueFlags & VK_QUEUE_COMPUTE_BIT)) {
                physical = candidate;
                queueFamily = i;
                vkGetPhysicalDeviceProperties(candidate, &properties);
                break;
            }
        }
        if (physical != VK_NULL_HANDLE) break;
    }
    if (physical == VK_NULL_HANDLE) {
        vkDestroyInstance(instance, nullptr);
        return env->NewStringUTF("{\"passed\":false,\"stage\":\"findComputeQueue\"}");
    }

    float priority = 1.0f;
    VkDeviceQueueCreateInfo queueInfo{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    queueInfo.queueFamilyIndex = queueFamily;
    queueInfo.queueCount = 1;
    queueInfo.pQueuePriorities = &priority;
    VkDeviceCreateInfo deviceInfo{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    deviceInfo.queueCreateInfoCount = 1;
    deviceInfo.pQueueCreateInfos = &queueInfo;
    result = vkCreateDevice(physical, &deviceInfo, nullptr, &device);
    if (result != VK_SUCCESS) {
        vkDestroyInstance(instance, nullptr);
        return env->NewStringUTF(fail("vkCreateDevice", result).c_str());
    }
    VkQueue queue = VK_NULL_HANDLE;
    vkGetDeviceQueue(device, queueFamily, 0, &queue);

    const VkDeviceSize bytes = sizeof(float) * 4;
    VkBufferCreateInfo bufferInfo{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    bufferInfo.size = bytes;
    bufferInfo.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
    bufferInfo.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    result = vkCreateBuffer(device, &bufferInfo, nullptr, &buffer);
    if (result != VK_SUCCESS) { response = fail("vkCreateBuffer", result); goto cleanup; }

    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device, buffer, &requirements);
    VkPhysicalDeviceMemoryProperties memoryProperties{};
    vkGetPhysicalDeviceMemoryProperties(physical, &memoryProperties);
    uint32_t memoryType = UINT32_MAX;
    for (uint32_t i = 0; i < memoryProperties.memoryTypeCount; ++i) {
        const auto flags = memoryProperties.memoryTypes[i].propertyFlags;
        if ((requirements.memoryTypeBits & (1u << i)) &&
            (flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) &&
            (flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) {
            memoryType = i;
            break;
        }
    }
    if (memoryType == UINT32_MAX) { response = "{\"passed\":false,\"stage\":\"findCoherentHostMemory\"}"; goto cleanup; }

    VkMemoryAllocateInfo allocation{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    allocation.allocationSize = requirements.size;
    allocation.memoryTypeIndex = memoryType;
    result = vkAllocateMemory(device, &allocation, nullptr, &memory);
    if (result != VK_SUCCESS) { response = fail("vkAllocateMemory", result); goto cleanup; }
    result = vkBindBufferMemory(device, buffer, memory, 0);
    if (result != VK_SUCCESS) { response = fail("vkBindBufferMemory", result); goto cleanup; }

    void* mapped = nullptr;
    result = vkMapMemory(device, memory, 0, bytes, 0, &mapped);
    if (result != VK_SUCCESS) { response = fail("vkMapMemory", result); goto cleanup; }
    float initial[4] = {1.f, 2.f, 3.f, 4.f};
    std::memcpy(mapped, initial, bytes);
    vkUnmapMemory(device, memory);

    VkDescriptorSetLayoutBinding binding{};
    binding.binding = 0;
    binding.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    binding.descriptorCount = 1;
    binding.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    VkDescriptorSetLayoutCreateInfo descriptorInfo{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    descriptorInfo.bindingCount = 1;
    descriptorInfo.pBindings = &binding;
    result = vkCreateDescriptorSetLayout(device, &descriptorInfo, nullptr, &descriptorLayout);
    if (result != VK_SUCCESS) { response = fail("vkCreateDescriptorSetLayout", result); goto cleanup; }

    VkShaderModuleCreateInfo shaderInfo{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    shaderInfo.codeSize = kVulkanComputeShaderSize;
    shaderInfo.pCode = kVulkanComputeShader;
    result = vkCreateShaderModule(device, &shaderInfo, nullptr, &shader);
    if (result != VK_SUCCESS) { response = fail("vkCreateShaderModule", result); goto cleanup; }

    VkPipelineLayoutCreateInfo layoutInfo{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    layoutInfo.setLayoutCount = 1;
    layoutInfo.pSetLayouts = &descriptorLayout;
    result = vkCreatePipelineLayout(device, &layoutInfo, nullptr, &pipelineLayout);
    if (result != VK_SUCCESS) { response = fail("vkCreatePipelineLayout", result); goto cleanup; }

    VkPipelineShaderStageCreateInfo stage{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO};
    stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    stage.module = shader;
    stage.pName = "main";
    VkComputePipelineCreateInfo pipelineInfo{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
    pipelineInfo.stage = stage;
    pipelineInfo.layout = pipelineLayout;
    result = vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipelineInfo, nullptr, &pipeline);
    if (result != VK_SUCCESS) { response = fail("vkCreateComputePipelines", result); goto cleanup; }

    VkDescriptorPoolSize poolSize{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1};
    VkDescriptorPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    poolInfo.maxSets = 1;
    poolInfo.poolSizeCount = 1;
    poolInfo.pPoolSizes = &poolSize;
    result = vkCreateDescriptorPool(device, &poolInfo, nullptr, &descriptorPool);
    if (result != VK_SUCCESS) { response = fail("vkCreateDescriptorPool", result); goto cleanup; }
    VkDescriptorSetAllocateInfo setAllocation{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    setAllocation.descriptorPool = descriptorPool;
    setAllocation.descriptorSetCount = 1;
    setAllocation.pSetLayouts = &descriptorLayout;
    VkDescriptorSet descriptorSet = VK_NULL_HANDLE;
    result = vkAllocateDescriptorSets(device, &setAllocation, &descriptorSet);
    if (result != VK_SUCCESS) { response = fail("vkAllocateDescriptorSets", result); goto cleanup; }
    VkDescriptorBufferInfo descriptorBuffer{buffer, 0, bytes};
    VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    write.dstSet = descriptorSet;
    write.dstBinding = 0;
    write.descriptorCount = 1;
    write.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    write.pBufferInfo = &descriptorBuffer;
    vkUpdateDescriptorSets(device, 1, &write, 0, nullptr);

    VkCommandPoolCreateInfo commandPoolInfo{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    commandPoolInfo.queueFamilyIndex = queueFamily;
    result = vkCreateCommandPool(device, &commandPoolInfo, nullptr, &commandPool);
    if (result != VK_SUCCESS) { response = fail("vkCreateCommandPool", result); goto cleanup; }
    VkCommandBufferAllocateInfo commandAllocation{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    commandAllocation.commandPool = commandPool;
    commandAllocation.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    commandAllocation.commandBufferCount = 1;
    VkCommandBuffer command = VK_NULL_HANDLE;
    result = vkAllocateCommandBuffers(device, &commandAllocation, &command);
    if (result != VK_SUCCESS) { response = fail("vkAllocateCommandBuffers", result); goto cleanup; }
    VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    result = vkBeginCommandBuffer(command, &begin);
    if (result != VK_SUCCESS) { response = fail("vkBeginCommandBuffer", result); goto cleanup; }
    vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
    vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, 1, &descriptorSet, 0, nullptr);
    vkCmdDispatch(command, 1, 1, 1);
    VkBufferMemoryBarrier barrier{VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER};
    barrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    barrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barrier.buffer = buffer;
    barrier.offset = 0;
    barrier.size = bytes;
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 0, nullptr, 1, &barrier, 0, nullptr);
    result = vkEndCommandBuffer(command);
    if (result != VK_SUCCESS) { response = fail("vkEndCommandBuffer", result); goto cleanup; }
    VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &command;
    result = vkQueueSubmit(queue, 1, &submit, VK_NULL_HANDLE);
    if (result != VK_SUCCESS) { response = fail("vkQueueSubmit", result); goto cleanup; }
    result = vkQueueWaitIdle(queue);
    if (result != VK_SUCCESS) { response = fail("vkQueueWaitIdle", result); goto cleanup; }

    result = vkMapMemory(device, memory, 0, bytes, 0, &mapped);
    if (result != VK_SUCCESS) { response = fail("vkMapMemoryReadback", result); goto cleanup; }
    float output[4];
    std::memcpy(output, mapped, bytes);
    vkUnmapMemory(device, memory);
    bool correct = std::fabs(output[0] - 3.f) < 0.0001f &&
                   std::fabs(output[1] - 5.f) < 0.0001f &&
                   std::fabs(output[2] - 7.f) < 0.0001f &&
                   std::fabs(output[3] - 9.f) < 0.0001f;
    {
        std::ostringstream out;
        out << "{\"passed\":" << (correct ? "true" : "false")
            << ",\"gpuComputeDispatchSubmitted\":true"
            << ",\"deviceName\":\"" << properties.deviceName << "\""
            << ",\"queueFamilyIndex\":" << queueFamily
            << ",\"workgroups\":[1,1,1],\"invocations\":4"
            << ",\"input\":[1,2,3,4],\"output\":["
            << output[0] << "," << output[1] << "," << output[2] << "," << output[3] << "]"
            << ",\"expectedOutput\":[3,5,7,9]"
            << ",\"note\":\"A Vulkan compute shader was submitted to the device queue and its storage-buffer output was read back. This proves native Vulkan GPU compute, not ExecuTorch delegate execution.\"}";
        response = out.str();
    }

cleanup:
    if (device != VK_NULL_HANDLE) {
        if (commandPool != VK_NULL_HANDLE) vkDestroyCommandPool(device, commandPool, nullptr);
        if (descriptorPool != VK_NULL_HANDLE) vkDestroyDescriptorPool(device, descriptorPool, nullptr);
        if (pipeline != VK_NULL_HANDLE) vkDestroyPipeline(device, pipeline, nullptr);
        if (pipelineLayout != VK_NULL_HANDLE) vkDestroyPipelineLayout(device, pipelineLayout, nullptr);
        if (shader != VK_NULL_HANDLE) vkDestroyShaderModule(device, shader, nullptr);
        if (descriptorLayout != VK_NULL_HANDLE) vkDestroyDescriptorSetLayout(device, descriptorLayout, nullptr);
        if (buffer != VK_NULL_HANDLE) vkDestroyBuffer(device, buffer, nullptr);
        if (memory != VK_NULL_HANDLE) vkFreeMemory(device, memory, nullptr);
        vkDestroyDevice(device, nullptr);
    }
    if (instance != VK_NULL_HANDLE) vkDestroyInstance(instance, nullptr);
    return env->NewStringUTF(response.empty() ? "{\"passed\":false,\"stage\":\"unknown\"}" : response.c_str());
}
