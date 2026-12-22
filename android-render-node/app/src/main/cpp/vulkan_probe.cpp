#include <jni.h>
#include <vulkan/vulkan.h>
#include <sstream>
#include <string>
#include <vector>

static std::string jsonEscape(const char* value) {
    std::string out;
    for (const char* p = value ? value : ""; *p; ++p) {
        if (*p == '"' || *p == '\\') out += '\\';
        if (*p == '\n' || *p == '\r') out += ' ';
        else out += *p;
    }
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_studio_zypher_rendernode_VulkanNative_inspect(JNIEnv* env, jobject) {
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "Zypher Render Node";
    app.applicationVersion = 1;
    app.pEngineName = "Zypher Vulkan Probe";
    app.engineVersion = 1;
    app.apiVersion = VK_API_VERSION_1_0;

    VkInstanceCreateInfo create{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    create.pApplicationInfo = &app;
    VkInstance instance = VK_NULL_HANDLE;
    VkResult result = vkCreateInstance(&create, nullptr, &instance);
    if (result != VK_SUCCESS) {
        std::ostringstream out;
        out << "{\"available\":false,\"stage\":\"vkCreateInstance\",\"vkResult\":" << result << "}";
        return env->NewStringUTF(out.str().c_str());
    }

    uint32_t count = 0;
    result = vkEnumeratePhysicalDevices(instance, &count, nullptr);
    if (result != VK_SUCCESS || count == 0) {
        vkDestroyInstance(instance, nullptr);
        std::ostringstream out;
        out << "{\"available\":false,\"stage\":\"vkEnumeratePhysicalDevices\",\"vkResult\":" << result << ",\"deviceCount\":" << count << "}";
        return env->NewStringUTF(out.str().c_str());
    }

    std::vector<VkPhysicalDevice> devices(count);
    vkEnumeratePhysicalDevices(instance, &count, devices.data());
    for (VkPhysicalDevice device : devices) {
        VkPhysicalDeviceProperties props{};
        vkGetPhysicalDeviceProperties(device, &props);
        uint32_t queueCount = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(device, &queueCount, nullptr);
        std::vector<VkQueueFamilyProperties> queues(queueCount);
        vkGetPhysicalDeviceQueueFamilyProperties(device, &queueCount, queues.data());
        bool compute = false;
        uint32_t computeIndex = 0;
        for (uint32_t i = 0; i < queueCount; ++i) {
            if ((queues[i].queueFlags & VK_QUEUE_COMPUTE_BIT) && queues[i].queueCount > 0) {
                compute = true;
                computeIndex = i;
                break;
            }
        }
        std::ostringstream out;
        out << "{\"available\":true"
            << ",\"deviceName\":\"" << jsonEscape(props.deviceName) << "\""
            << ",\"vendorId\":" << props.vendorID
            << ",\"deviceId\":" << props.deviceID
            << ",\"apiVersion\":" << props.apiVersion
            << ",\"deviceType\":" << static_cast<int>(props.deviceType)
            << ",\"computeQueueAvailable\":" << (compute ? "true" : "false")
            << ",\"computeQueueFamilyIndex\":" << (compute ? static_cast<int>(computeIndex) : -1)
            << ",\"deviceCount\":" << count
            << ",\"note\":\"Vulkan physical-device and compute-queue discovery only; not proof of ExecuTorch delegate execution.\"}";
        vkDestroyInstance(instance, nullptr);
        return env->NewStringUTF(out.str().c_str());
    }
    vkDestroyInstance(instance, nullptr);
    return env->NewStringUTF("{\"available\":false,\"stage\":\"deviceInspection\"}");
}
